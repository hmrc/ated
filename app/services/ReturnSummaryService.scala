/*
 * Copyright 2023 HM Revenue & Customs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package services

import connectors.{EtmpReturnsConnector, HipReturnsConnector}

import javax.inject.Inject
import models.*
import play.api.http.Status.*
import play.api.i18n.Lang.logger
import play.api.libs.json.{JsError, JsSuccess}
import uk.gov.hmrc.http.{HeaderCarrier, HttpResponse, InternalServerException}
import uk.gov.hmrc.play.bootstrap.config.ServicesConfig
import utils.ATEDFeatureSwitches
import utils.AtedConstants.*
import utils.ReliefUtils.*

import scala.concurrent.{ExecutionContext, Future}

class ReturnSummaryServiceImpl @Inject()(val etmpConnector: EtmpReturnsConnector,
                                         val hipConnector: HipReturnsConnector,
                                         val propertyDetailsService: PropertyDetailsService,
                                         val reliefsService: ReliefsService,
                                         val disposeLiabilityReturnService: DisposeLiabilityReturnService)(
                                         using override val sc: ServicesConfig) extends ReturnSummaryService

trait ReturnSummaryService {

  given sc: ServicesConfig

  def etmpConnector: EtmpReturnsConnector
  def hipConnector: HipReturnsConnector
  def propertyDetailsService: PropertyDetailsService
  def reliefsService: ReliefsService
  def disposeLiabilityReturnService: DisposeLiabilityReturnService

  val years: Int = 6

  private def createDraftReturns(reliefDrafts: Seq[ReliefsTaxAvoidance], liabilityDrafts: Seq[PropertyDetails],
                                 disposeLiabilityDrafts: Seq[DisposeLiabilityReturn]): Seq[DraftReturns] = {
    val reliefDraftSeq: Seq[DraftReturns] = reliefDrafts.map {
      a => convertDraftReliefsToDraftDescription(a).map(b => DraftReturns(a.periodKey, "", b, None, TypeReliefDraft))
    }.fold(Nil)((accumulatorList, actualList) => accumulatorList ++ actualList)

    val liabilityDraftSeq: Seq[DraftReturns] = liabilityDrafts.map {
      x => DraftReturns(x.periodKey, x.id, x.addressProperty.line_1 + " " + x.addressProperty.line_2,
            x.calculated.fold(None: Option[BigDecimal])(y => y.liabilityAmount),
            if (x.formBundleReturn.isDefined && x.id.length == 12) TypeChangeLiabilityDraft else TypeLiabilityDraft)
                              // 12 chars is the length of the formBundleNo,
                              // if it was 10 then it would be a return created from a previous year
    }

    val disposeLiabilityDraftsSeq: Seq[DraftReturns] = disposeLiabilityDrafts.map {
      x => DraftReturns(x.formBundleReturn.periodKey.trim.toInt, x.id,
        x.formBundleReturn.propertyDetails.address.addressLine1 + " " + x.formBundleReturn.propertyDetails.address.addressLine2,
        x.calculated.fold(None: Option[BigDecimal])(y => Some(y.liabilityAmount)), TypeDisposeLiabilityDraft)
    }

    reliefDraftSeq ++ liabilityDraftSeq ++ disposeLiabilityDraftsSeq
  }

  def getPartialSummaryReturn(atedRef: String)(using ec: ExecutionContext): Future[SummaryReturnsModel] = {
    val reliefDraftsFuture = reliefsService.retrieveDraftReliefs(atedRef)
    val liabilityDraftsFuture = propertyDetailsService.retrieveDraftPropertyDetails(atedRef)
    val disposeLiabilityDraftsFuture = disposeLiabilityReturnService.retrieveDraftDisposeLiabilityReturns(atedRef)

    for {
      reliefDrafts <- reliefDraftsFuture
      liabilityDrafts <- liabilityDraftsFuture
      disposeLiabilityDrafts <- disposeLiabilityDraftsFuture
    } yield {
      val allDraftReturns = createDraftReturns(reliefDrafts, liabilityDrafts, disposeLiabilityDrafts)
      val draftReturnsPeriods = allDraftReturns.map(_.periodKey)
      val allPeriodsInSeq = draftReturnsPeriods
      if (allPeriodsInSeq.nonEmpty) {
        val allPeriods = allPeriodsInSeq.map(a => a).distinct.sortWith(_ > _)
        val periodSummaryReturns: Seq[PeriodSummaryReturns] = allPeriods.map { pk =>
          val draftReturns = allDraftReturns.filter(_.periodKey == pk)
          PeriodSummaryReturns(pk, draftReturns, None)
        }
        SummaryReturnsModel(None, periodSummaryReturns)
      } else {
        SummaryReturnsModel(None, Nil) //means we did call to api9 - found 404, also no drafts at all
      }
    }
  }

  def getFullSummaryReturns(atedRef: String)(using ec: ExecutionContext, hc: HeaderCarrier): Future[SummaryReturnsModel] = {
    val etmpReturnsFuture = {
      if (ATEDFeatureSwitches.hipSwitch().enabled) {
        hipConnector.getSummaryReturns(atedRef, years)
      } else {
        etmpConnector.getSummaryReturns(atedRef, years)
      }
    }
    val reliefDraftsFuture = reliefsService.retrieveDraftReliefs(atedRef)
    val liabilityDraftsFuture = propertyDetailsService.retrieveDraftPropertyDetails(atedRef)
    val disposeLiabilityDraftsFuture = disposeLiabilityReturnService.retrieveDraftDisposeLiabilityReturns(atedRef)

    def extractEtmpReturns(etmpResponse: HttpResponse, atedRef: String):  Either[Exception, Option[EtmpGetReturnsResponse]] ={
      etmpResponse.status match {
        case OK =>
          val etmpData = etmpResponse.json.validate[EtmpGetReturnsResponse]
          etmpData match {
            case JsSuccess(value, path) => Right(Some(value))
            case JsError(errors) => Left(InternalServerException(s"Could not parse ETMP data: $errors"))
          }
        case NOT_FOUND =>
          logger.warn(s"No data found in ETMP for $atedRef")
          Right(None)
        case status => Left(InternalServerException(s"Unexpected response from ETMP: $status for atedRef: $atedRef"))
      }
    }
    for {
      etmpReturnsResponse <- etmpReturnsFuture
      reliefDrafts <- reliefDraftsFuture
      liabilityDrafts <- liabilityDraftsFuture
      disposeLiabilityDrafts <- disposeLiabilityDraftsFuture
    } yield {
      val allDraftReturns = createDraftReturns(reliefDrafts, liabilityDrafts, disposeLiabilityDrafts)
      val etmpReturns = extractEtmpReturns(etmpReturnsResponse, atedRef)
      etmpReturns match {
        case Right(Some(x)) => createSubmittedReturnsFromEtmpAndDraft(x, allDraftReturns)
        case _ =>
          val draftReturnsPeriods = allDraftReturns.map(_.periodKey)
          val allPeriodsInSeq = draftReturnsPeriods
          if (allPeriodsInSeq.nonEmpty) {
            val allPeriods = allPeriodsInSeq.map(a => a).distinct.sortWith(_ > _)
            val periodSummaryReturns: Seq[PeriodSummaryReturns] = allPeriods.map { pk =>
              val draftReturns = allDraftReturns.filter(_.periodKey == pk)
              PeriodSummaryReturns(pk, draftReturns, None)
            }
            SummaryReturnsModel(None, periodSummaryReturns)
          } else {
            SummaryReturnsModel(None, Nil) //means we did call to api9 - found 404, also no drafts at all
          }
      }
    }
  }

  def filterReturnsByOldAndNew(etmpPropertySummary : Seq[EtmpPropertySummary]) : (Seq[SubmittedLiabilityReturns], Seq[SubmittedLiabilityReturns]) = {
    given returnOrdering: Ordering[EtmpReturn] = Ordering.by { (etmp: EtmpReturn) =>
      (etmp.dateOfSubmission, etmp.changeAllowed)
    }

    val liabilityReturnsTuple = etmpPropertySummary.map{
      property =>
        val address = property.addressLine1 + " " + property.addressLine2

        val orderedReturns = property.`return`.sorted.reverse.map(
          f => SubmittedLiabilityReturns(f.formBundleNumber, address, f.liabilityAmount, f.dateFrom, f.dateTo, f.dateOfSubmission, f.changeAllowed, f.paymentReference)
        )
        orderedReturns.toList match {
          case head :: second :: tail =>
            (head.dateOfSubmission == second.dateOfSubmission, head.changeAllowed, second.changeAllowed) match {
              case (true, true, false) => (List(head), second :: tail)
              case (true, true, true) => (List(head, second), tail)
              case (true, false, false) => (List(head, second), tail)
              case _ => (List(head), second :: tail)
            }
          case head :: tail => (List(head), tail)
          case Nil => (Nil, Nil)
        }
    }

    val currentLiabilityReturns = liabilityReturnsTuple.flatMap(_._1)
    val oldLiabilityReturns = liabilityReturnsTuple.flatMap(_._2)
    (currentLiabilityReturns, oldLiabilityReturns)
  }


  def createSubmittedReturnsFromEtmpAndDraft(x : EtmpGetReturnsResponse, allDraftReturns: Seq[DraftReturns]) = {
    def convertReliefs(reliefs : Option[Seq[EtmpReliefReturnsSummary]]) : Seq[SubmittedReliefReturns] = {
      reliefs.fold(Nil: Seq[SubmittedReliefReturns])(b => b.map { c =>
        SubmittedReliefReturns(c.formBundleNumber, atedReliefNameForEtmpReliefName(c.relief), c.reliefStartDate, c.reliefEndDate,
          c.dateOfSubmission, c.taxAvoidanceScheme, c.taxAvoidancePromoterReference)
      })
    }

    val summaryReturns: Seq[SubmittedReturns] = x.periodData.map { a =>
      val submittedReliefs = convertReliefs(a.returnData.reliefReturnSummary)
      val liabilityDataSeq: Seq[EtmpLiabilityReturnSummary] = a.returnData.liabilityReturnSummary.fold(Nil: Seq[EtmpLiabilityReturnSummary])(b => b)
      val etmpPropertySummary: Seq[EtmpPropertySummary] = liabilityDataSeq.map(b => b.propertySummary.
        fold(Nil: Seq[EtmpPropertySummary])(c => c)).fold(Nil)((accList, actList) => accList ++ actList)

      val submittedReturnsTuple = filterReturnsByOldAndNew(etmpPropertySummary)

      val periodKey = a.periodKey.trim.toInt
      SubmittedReturns(periodKey, submittedReliefs, submittedReturnsTuple._1, submittedReturnsTuple._2)
    }
    groupReturnsByPeriod(x.atedBalance, summaryReturns, allDraftReturns)
  }


  private def groupReturnsByPeriod(atedBalance: BigDecimal, submittedReturns: Seq[SubmittedReturns], allDraftReturns: Seq[DraftReturns]):SummaryReturnsModel = {
    def createPeriodSummaryReturns(allPeriods: Seq[Int]) = {
      val allPeriodsSorted = allPeriods.map(a => a).distinct.sortWith(_ > _)
      allPeriodsSorted.map { pk =>
        val submittedPeriodReturns = submittedReturns.find(_.periodKey == pk)
        val draftReturns = allDraftReturns.filter(_.periodKey == pk)
        PeriodSummaryReturns(pk, draftReturns, submittedPeriodReturns)
      }
    }

    val submittedReturnPeriods = submittedReturns.map(_.periodKey)
    val draftReturnsPeriods = allDraftReturns.map(_.periodKey)
    val allPeriodsInSeq = submittedReturnPeriods ++ draftReturnsPeriods
    if (allPeriodsInSeq.nonEmpty) {
      createPeriodSummaryReturns(allPeriodsInSeq)
      SummaryReturnsModel(Some(atedBalance), createPeriodSummaryReturns(allPeriodsInSeq))
    } else {
      SummaryReturnsModel(None, Nil) //means we did call to api9 - found 404, also no drafts at all
    }
  }
}
