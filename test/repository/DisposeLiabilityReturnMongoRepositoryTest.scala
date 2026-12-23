/*
 * Copyright 2026 HM Revenue & Customs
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

import ch.qos.logback.classic.{Level, Logger}
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import crypto.MongoCryptoProvider
import metrics.ServiceMetrics
import models.DisposeLiabilityReturn
import org.apache.pekko.util.ccompat.JavaConverters.ListHasAsScala
import org.mongodb.scala.{MongoCollection, SingleObservableFuture}
import org.mongodb.scala.bson.collection.immutable.Document
import org.scalatest.matchers.should.Matchers.shouldBe
import org.scalatestplus.mockito.MockitoSugar.mock
import org.scalatestplus.play.PlaySpec
import org.scalatestplus.play.guice.GuiceOneAppPerSuite
import org.slf4j.LoggerFactory
import play.api.libs.json.Format.GenericFormat
import play.api.libs.json.OFormat.oFormatFromReadsAndOWrites
import play.api.libs.json.{JsArray, JsObject, JsValue, Json, OFormat, Reads}
import uk.gov.hmrc.crypto.{Decrypter, Encrypter}
import uk.gov.hmrc.mongo.test.DefaultPlayMongoRepositorySupport
import uk.gov.hmrc.play.bootstrap.config.ServicesConfig
import uk.gov.hmrc.mongo.CurrentTimestampSupport
import uk.gov.hmrc.mongo.lock.MongoLockRepository
import utils.{ATEDFeatureSwitches, FeatureSwitch}

import scala.concurrent.duration.Duration
import scala.concurrent.ExecutionContext
import scala.reflect.io.File
import scala.concurrent.Await.result as awaitResult

private class DisposeLiabilityReturnMongoRepositoryTest extends PlaySpec with GuiceOneAppPerSuite with DefaultPlayMongoRepositorySupport[DisposeLiabilityReturn] {
  private val mongoCrypto: MongoCryptoProvider = app.injector.instanceOf[MongoCryptoProvider]
  private lazy val lockRepository = new MongoLockRepository(mongoComponent, new CurrentTimestampSupport())

  given mockServicesConfig: ServicesConfig = mock[ServicesConfig]
  given crypto: (Encrypter & Decrypter) = mongoCrypto.crypto
  given ExecutionContext = scala.concurrent.ExecutionContext.Implicits.global
  given OFormat[DisposeLiabilityReturn] = DisposeLiabilityReturn.formats

  override protected val repository: DisposeLiabilityReturnRepository = new DisposeLiabilityReturnRepository(mongoComponent, metrics = mock[ServiceMetrics], lockRepository)

  "DisposeLiabilityReturnRepository" must {

    "have a ttl index defined" in {
      // automatically tested by DefaultPlayMongoRepositorySupport
    }

    "calling deleteOlderDrafts" should {

      "not to delete older drafts if feature switch is disabled" in {
        FeatureSwitch.disable(ATEDFeatureSwitches.deleteOlderDrafts())
        awaitResult(repository.collection.deleteMany(Document()).toFuture(), Duration(30, "seconds"))

        val disposeLiabilityReturnDataFile = File("test/resources/DisposeLiabilityInsertData.json")
        val jsonFormatDrafts: JsValue = Json.parse(disposeLiabilityReturnDataFile.slurp())
        val jsonSeq: Seq[JsObject] = jsonFormatDrafts.as[JsArray].value.map(_.as[JsObject]).toSeq
        val documents = jsonSeq.map(obj => Document(obj.toString()))
        val rawCollection: MongoCollection[Document] = repository.collection.withDocumentClass[Document]()

        awaitResult(rawCollection.insertMany(documents).toFuture(), Duration(30, "seconds"))
        awaitResult(repository.collection.countDocuments().toFuture(), Duration(30, "seconds")) shouldBe jsonSeq.size

        awaitResult(repository.deleteOlderDrafts(), Duration(30, "seconds"))
        awaitResult(repository.collection.countDocuments().toFuture(), Duration(30, "seconds")) shouldBe jsonSeq.size

        awaitResult(repository.collection.deleteMany(Document()).toFuture(), Duration(30, "seconds"))
      }

      "delete older drafts if feature switch is enabled" in {
        FeatureSwitch.enable(ATEDFeatureSwitches.deleteOlderDrafts())
        awaitResult(repository.collection.deleteMany(Document()).toFuture(), Duration(30, "seconds"))

        val disposeLiabilityReturnDataFile = File("test/resources/DisposeLiabilityInsertData.json")
        val jsonFormatDrafts: JsValue = Json.parse(disposeLiabilityReturnDataFile.slurp())
        val jsonSeq: Seq[JsObject] = jsonFormatDrafts.as[JsArray].value.map(_.as[JsObject]).toSeq
        val documents = jsonSeq.map(obj => Document(Json.stringify(obj)))
        val rawCollection: MongoCollection[Document] = repository.collection.withDocumentClass[Document]()

        awaitResult(rawCollection.insertMany(documents).toFuture(),  Duration(30, "seconds"))
        awaitResult(repository.collection.countDocuments().toFuture(),  Duration(30, "seconds")) shouldBe jsonSeq.size

        awaitResult(repository.deleteOlderDrafts(),  Duration(30, "seconds"))
        awaitResult(repository.collection.countDocuments().toFuture(),  Duration(30, "seconds")) shouldBe 1

        awaitResult(repository.collection.deleteMany(Document()).toFuture(), Duration(30, "seconds"))
        FeatureSwitch.disable(ATEDFeatureSwitches.deleteOlderDrafts())
      }

      "find older drafts if feature switch is enabled" in {

        FeatureSwitch.enable(ATEDFeatureSwitches.findOlderDrafts())
        awaitResult(repository.collection.deleteMany(Document()).toFuture(), Duration(30, "seconds"))

        val logger = LoggerFactory
          .getLogger(classOf[DisposeLiabilityReturnRepository])
          .asInstanceOf[Logger]
        val appender = new ListAppender[ILoggingEvent]()
        appender.start()
        logger.addAppender(appender)
        val originalLogLevel = logger.getLevel
        logger.setLevel(Level.WARN)

        val disposeLiabilityReturnDataFile = File("test/resources/DisposeLiabilityInsertData.json")
        val jsonFormatDrafts: JsValue = Json.parse(disposeLiabilityReturnDataFile.slurp())
        val jsonSeq: Seq[JsObject] = jsonFormatDrafts.as[JsArray].value.map(_.as[JsObject]).toSeq
        val documents = jsonSeq.map(obj => Document(Json.stringify(obj)))
        val rawCollection: MongoCollection[Document] = repository.collection.withDocumentClass[Document]()

        awaitResult(rawCollection.insertMany(documents).toFuture(), Duration(30, "seconds"))
        awaitResult(repository.collection.countDocuments().toFuture(), Duration(30, "seconds")) shouldBe jsonSeq.size

        try {
          awaitResult(repository.findOlderDrafts(), Duration(30, "seconds"))

          val messages = appender.list.asScala.map(_.getFormattedMessage)
          messages must contain("Found 4 older drafts that can be deleted from collection disposeLiabilityReturns")
        } finally {
          logger.detachAppender(appender)
          logger.setLevel(originalLogLevel)
          appender.stop()

          FeatureSwitch.disable(ATEDFeatureSwitches.findOlderDrafts())
          awaitResult(repository.collection.deleteMany(Document()).toFuture(), Duration(30, "seconds"))
        }
      }
    }
  }
}
