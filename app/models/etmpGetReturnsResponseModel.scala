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

package models

import java.time.LocalDate
import play.api.libs.functional.syntax.*
import play.api.libs.json.{JsError, JsNumber, JsPath, JsString, JsSuccess, Json, OFormat, OWrites, Reads}
import play.api.libs.json.Writes.*
import play.api.libs.json.Reads.*

case class EtmpReturn(formBundleNumber: String,
                      dateOfSubmission: LocalDate,
                      dateFrom: LocalDate,
                      dateTo: LocalDate,
                      liabilityAmount: BigDecimal,
                      paymentReference: String,
                      changeAllowed: Boolean)

object EtmpReturn {
   given formats: OFormat[EtmpReturn] = Json.format[EtmpReturn]
}

case class EtmpPropertySummary(contractObject: String,
                               titleNumber: Option[String] = None,
                               addressLine1: String,
                               addressLine2: String,
                               `return`: Seq[EtmpReturn])

object EtmpPropertySummary {
  private val stringOrNumberReads: Reads[String] = Reads {
    case JsString(string) => JsSuccess(string)
    case JsNumber(number) => JsSuccess(number.bigDecimal.toPlainString)
    case _ => JsError("error parsing address field.  Not a String or Number")

  }
  given reads: Reads[EtmpPropertySummary] = (
    (JsPath \ "contractObject").read[String] and
      (JsPath \ "titleNumber").readNullable[String] and
      (JsPath \ "addressLine1").read(stringOrNumberReads) and
      (JsPath \ "addressLine2").read(stringOrNumberReads) and
      (JsPath \ "return").read[Seq[EtmpReturn]]
    ) (EtmpPropertySummary.apply _)
  given writes: OWrites[EtmpPropertySummary] = Json.writes[EtmpPropertySummary]
}


case class EtmpLiabilityReturnSummary(propertySummary: Option[Seq[EtmpPropertySummary]] = None)

object EtmpLiabilityReturnSummary {
  given formats: OFormat[EtmpLiabilityReturnSummary] = Json.format[EtmpLiabilityReturnSummary]
}

case class EtmpReliefReturnsSummary(formBundleNumber: String,
                                    dateOfSubmission: LocalDate,
                                    relief: String,
                                    reliefStartDate: LocalDate,
                                    reliefEndDate: LocalDate,
                                    arn: Option[String] = None,
                                    taxAvoidanceScheme: Option[String] = None,
                                    taxAvoidancePromoterReference: Option[String] = None)

object EtmpReliefReturnsSummary {
  given formats: OFormat[EtmpReliefReturnsSummary] = Json.format[EtmpReliefReturnsSummary]
}

case class EtmpReturnData(reliefReturnSummary: Option[Seq[EtmpReliefReturnsSummary]] = None,
                          liabilityReturnSummary: Option[Seq[EtmpLiabilityReturnSummary]] = None)

object EtmpReturnData {
  given formats: OFormat[EtmpReturnData] = Json.format[EtmpReturnData]
}

case class EtmpPeriodSummary(periodKey: String, returnData: EtmpReturnData)

object EtmpPeriodSummary {
  given formats: OFormat[EtmpPeriodSummary] = Json.format[EtmpPeriodSummary]
}

case class EtmpGetReturnsResponse(
                                   safeId: String,
                                   organisationName: String,
                                   periodData: Seq[EtmpPeriodSummary],
                                   atedBalance: BigDecimal
                                 )

object EtmpGetReturnsResponse {

  given reads: Reads[EtmpGetReturnsResponse] = (
    (JsPath \ "safeId").read[String] and
      (JsPath \ "organisationName").read[String] and
      (JsPath \ "periodData").read[Seq[EtmpPeriodSummary]] and
      //because ETMP returns padded with spaces
      (JsPath \ "atedBalance").read[String].map(a => BigDecimal(a.trim.replaceAll("\\s+", "")))
    ) (EtmpGetReturnsResponse.apply _)

  given writes: OWrites[EtmpGetReturnsResponse] = Json.writes[EtmpGetReturnsResponse]
}
