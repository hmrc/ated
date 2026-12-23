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

package repository

import crypto.MongoCryptoProvider
import metrics.{MetricsEnum, ServiceMetrics}
import models.DisposeLiabilityReturn

import java.time.{Instant, ZoneId, ZonedDateTime}
import org.mongodb.scala.model.Filters.*
import org.mongodb.scala.model.Indexes.ascending
import org.mongodb.scala.model.{IndexModel, IndexOptions, ReplaceOptions}
import play.api.Logging
import uk.gov.hmrc.crypto.{Decrypter, Encrypter}
import uk.gov.hmrc.mongo.MongoComponent
import uk.gov.hmrc.mongo.play.json.{Codecs, PlayMongoRepository}
import uk.gov.hmrc.mongo.lock.{LockService, MongoLockRepository}
import uk.gov.hmrc.mdc.Mdc.preservingMdc
import models.mongo.MongoDateTimeFormats
import uk.gov.hmrc.mdc.Mdc
import uk.gov.hmrc.play.bootstrap.config.ServicesConfig
import utils.ATEDFeatureSwitches

import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}
import scala.concurrent.duration.{Duration, SECONDS}

sealed trait DisposeLiabilityReturnCache
case object DisposeLiabilityReturnCached extends DisposeLiabilityReturnCache
case object DisposeLiabilityReturnCacheError extends DisposeLiabilityReturnCache

sealed trait DisposeLiabilityReturnDelete
case object DisposeLiabilityReturnDeleted extends DisposeLiabilityReturnDelete
case object DisposeLiabilityReturnDeleteError extends DisposeLiabilityReturnDelete

trait DisposeLiabilityReturnMongoRepository extends PlayMongoRepository[DisposeLiabilityReturn] {
  def cacheDisposeLiabilityReturns(disposeLiabilityReturn: DisposeLiabilityReturn): Future[DisposeLiabilityReturnCache]
  def fetchDisposeLiabilityReturns(atedRefNo: String): Future[Seq[DisposeLiabilityReturn]]
  def metrics: ServiceMetrics
}

@Singleton
class DisposeLiabilityReturnMongoWrapperImpl @Inject()(val mongo: MongoComponent,
                                                       val serviceMetrics: ServiceMetrics, val mongoCrypto: MongoCryptoProvider, val lockRepository: MongoLockRepository, override val servicesConfig: ServicesConfig)(
  using val ec: ExecutionContext) extends DisposeLiabilityReturnMongoWrapper with Logging

trait DisposeLiabilityReturnMongoWrapper {
  given ec: ExecutionContext
  given compositeCrypto: (Encrypter & Decrypter) = mongoCrypto.crypto
  given servicesConfig: ServicesConfig

  val mongo: MongoComponent
  val serviceMetrics: ServiceMetrics
  val mongoCrypto: MongoCryptoProvider
  val lockRepository: MongoLockRepository

  private lazy val disposeLiabilityReturnRepository = new DisposeLiabilityReturnRepository(mongo, serviceMetrics, lockRepository)

  def apply(): DisposeLiabilityReturnMongoRepository = disposeLiabilityReturnRepository

  disposeLiabilityReturnRepository.findOlderDrafts()
  disposeLiabilityReturnRepository.deleteOlderDrafts()
}

class DisposeLiabilityReturnRepository(mongo: MongoComponent, val metrics: ServiceMetrics, lockRepository: MongoLockRepository)
                                                   (using crypto: Encrypter with Decrypter, ec: ExecutionContext, sc: ServicesConfig)
  extends PlayMongoRepository[DisposeLiabilityReturn](
    collectionName = "disposeLiabilityReturns",
    mongoComponent = mongo,
    domainFormat = DisposeLiabilityReturn.mongoFormats,
    indexes = Seq(
      IndexModel(ascending("id"), IndexOptions().name("idIndex").unique(true).sparse(true)),
      IndexModel(ascending("id", "periodKey", "atedRefNo"), IndexOptions().name("idAndperiodKeyAndAtedRefIndex").unique(true)),
      IndexModel(ascending("atedRefNo"), IndexOptions().name("atedRefIndex")),
      IndexModel(ascending("timeStamp"), IndexOptions().name("dispLiabilityDraftExpiry").expireAfter(60, TimeUnit.DAYS))
    ),
    extraCodecs = Seq(Codecs.playFormatCodec(MongoDateTimeFormats.tolerantDateTimeFormat)),
    replaceIndexes = true
  ) with DisposeLiabilityReturnMongoRepository with Logging {

  def cacheDisposeLiabilityReturns(disposeLiabilityReturn: DisposeLiabilityReturn): Future[DisposeLiabilityReturnCache] = {
    val timerContext = metrics.startTimer(MetricsEnum.RepositoryInsertDispLiability)
    val query = and(equal("atedRefNo", disposeLiabilityReturn.atedRefNo), equal("id", disposeLiabilityReturn.id))
    val disposeLiabilityReturnTimestampUpdate = disposeLiabilityReturn.copy(timeStamp = ZonedDateTime.now(ZoneId.of("UTC")))
    val replaceOptions = ReplaceOptions().upsert(true)

    preservingMdc(
      collection.replaceOne(query, disposeLiabilityReturnTimestampUpdate, replaceOptions).toFutureOption().map {
        case Some(writeResult) =>
          timerContext.stop()
          if (writeResult.wasAcknowledged() && writeResult.getModifiedCount == 1) {
            DisposeLiabilityReturnCached
          } else {
            DisposeLiabilityReturnCacheError
          }
        case None =>
          logger.warn("Failed to remove draft dispose liability")
          timerContext.stop()
          DisposeLiabilityReturnCacheError
        } recover {
          case e => logger.warn("Failed to remove draft dispose liability", e)
            timerContext.stop()
            DisposeLiabilityReturnCacheError
        }
    )
  }

  def fetchDisposeLiabilityReturns(atedRefNo: String): Future[Seq[DisposeLiabilityReturn]] = {
    val timerContext = metrics.startTimer(MetricsEnum.RepositoryFetchDispLiability)
    val query = equal("atedRefNo", atedRefNo)

    val result: Future[Option[Seq[DisposeLiabilityReturn]]] = preservingMdc {
      collection.find(query).collect().toFutureOption()
    }

    result onComplete {
      _ => timerContext.stop()
    }

    result map { _.toSeq.flatten}
  }

  private val LockIdFindDrafts = "find-old-drafts"
  private val LockTtlFindDrafts = Duration(30, SECONDS)
  private val lockKeeperFindDrafts = LockService(
    lockRepository = lockRepository,
    lockId = LockIdFindDrafts,
    ttl = LockTtlFindDrafts
  )

  private[repository] def findOlderDrafts(): Future[Option[Unit]] = {
    logger.info(s"findOlderDrafts feature switch is set to ${ATEDFeatureSwitches.findOlderDrafts().enabled}")

    if (ATEDFeatureSwitches.findOlderDrafts().enabled) {
      lockKeeperFindDrafts.withLock {
        Mdc.preservingMdc {
          val sixtyDaysAgo = Instant.now().minus(60, ChronoUnit.DAYS)
          val draftsNewerThanSixtyDays = gte("timeStamp", sixtyDaysAgo)
          val everyOtherDrafts = not(draftsNewerThanSixtyDays)
          collection
            .countDocuments(everyOtherDrafts)
            .toFutureOption()
            .map {
              case Some(count) => logger.warn(s"Found $count older drafts that can be deleted from collection $collectionName")
              case None => logger.warn(s"Error attempting to find deletable drafts from $collectionName")
            }
        }.recover {
          case e: Exception => logger.warn(s"Unable to obtain lock: $LockIdFindDrafts failed with ${e.getMessage}")
        }
      }
    } else {
      Future(None)
    }
  }

  private val LockIdDeleteDrafts = "delete-old-drafts"
  private val LockTtlDeleteDrafts = Duration(30, SECONDS)
  private val lockKeeper = LockService(
     lockRepository = lockRepository,
     lockId = LockIdDeleteDrafts,
     ttl = LockTtlDeleteDrafts
  )

  private[repository] def deleteOlderDrafts(): Future[Option[Unit]] = {
    logger.info(s"deleteOlderDrafts feature switch is set to ${ATEDFeatureSwitches.deleteOlderDrafts().enabled}")

    if (ATEDFeatureSwitches.deleteOlderDrafts().enabled) {
      lockKeeper.withLock {
        Mdc.preservingMdc {
          val sixtyDaysAgo = Instant.now().minus(60, ChronoUnit.DAYS)
          val draftsNewerThanSixtyDays = gte("timeStamp", sixtyDaysAgo)
          val everyOtherDrafts = not(draftsNewerThanSixtyDays)
          collection
            .deleteMany(everyOtherDrafts)
            .toFutureOption()
            .map {
              case Some(result) => logger.warn(s"Deleted ${result.getDeletedCount} older drafts from $collectionName")
              case None => logger.warn(s"Error attempting to delete older drafts from $collectionName")
            }
        }.recover {
          case e: Exception => logger.warn(s"Unable to obtain lock: $LockIdDeleteDrafts failed with ${e.getMessage}")
        }
      }
    } else {
      Future(None)
    }
  }

}
