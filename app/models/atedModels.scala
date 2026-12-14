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

import play.api.libs.json.{Format, JsError, JsResult, JsSuccess, JsValue, Json, OFormat, Reads}

import java.time.{LocalDate, ZoneId, ZonedDateTime}
import uk.gov.hmrc.crypto.{Decrypter, Encrypter}
import play.api.libs.json.Reads.*
import play.api.libs.json.Writes.*

case class ClientsAgent(
                         arn: String,
                         atedRefNo: String,
                         agentName: String,
                         agentRejected: Boolean = false,
                         isEtmpData: Boolean = false
                       )

object ClientsAgent {
  given formats: OFormat[ClientsAgent] = Json.format[ClientsAgent]
}

case class Client(atedReferenceNo: String, clientName: String)

// single client for an agent

object Client {
  given formats: OFormat[Client] = Json.format[Client]
}

case class DisposeLiability(dateOfDisposal: Option[LocalDate] = None, periodKey: Int)

object DisposeLiability {
  val formats: OFormat[DisposeLiability] = {
    Json.format[DisposeLiability]
  }
}

case class DisposeCalculated(liabilityAmount: BigDecimal, amountDueOrRefund: BigDecimal)

object DisposeCalculated {
  given formats: OFormat[DisposeCalculated] = Json.format[DisposeCalculated]
}

case class DisposeLiabilityReturn(atedRefNo: String,
                                  id: String,
                                  formBundleReturn: FormBundleReturn,
                                  disposeLiability: Option[DisposeLiability] = None,
                                  calculated: Option[DisposeCalculated] = None,
                                  bankDetails: Option[BankDetailsModel] = None,
                                  timeStamp: ZonedDateTime = ZonedDateTime.now(ZoneId.of("UTC")))

object DisposeLiabilityReturn {

  def formats(using crypto: Encrypter with Decrypter): OFormat[DisposeLiabilityReturn] = {
    given disposeLiabilityFormat: OFormat[DisposeLiability] = DisposeLiability.formats
    given bankDetailsModelFormat: Format[BankDetailsModel] = BankDetailsModel.format


    Json.format[DisposeLiabilityReturn]
  }

  def mongoFormats(using crypto: Encrypter with Decrypter): OFormat[DisposeLiabilityReturn] = {
    given bankDetailsModelFormat: Format[BankDetailsModel] = BankDetailsModel.format
    given disposeLiabilityFormat: OFormat[DisposeLiability] = DisposeLiability.formats

    import models.mongo.MongoDateTimeFormats.Implicits.mdDateTimeFormat

    Json.format[DisposeLiabilityReturn]
  }
}
