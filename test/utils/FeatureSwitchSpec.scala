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

package utils

import org.scalatestplus.mockito.MockitoSugar
import org.scalatestplus.play.PlaySpec
import uk.gov.hmrc.play.bootstrap.config.ServicesConfig

import scala.io.Source
import scala.util.Using

class FeatureSwitchSpec extends PlaySpec with MockitoSugar{
  given mockServicesConfig: ServicesConfig = mock[ServicesConfig]

  val applicationConfFileContents: String = Using.resource(Source.fromFile("conf/application.conf")) { source => source.getLines().mkString("") }
  
  "HIP Switch feature flag should be true by default" in {
    val hipSwitchFlagSetToTrue = applicationConfFileContents.contains("hipSwitch = true")

    withClue("HIP Switch feature flag should be true by default in application.conf:") {
      hipSwitchFlagSetToTrue mustBe true
    }
  }

  "findOlderDrafts feature flag should be false by default" in {
    val findOlderDraftsSetToFalse = applicationConfFileContents.contains("findOlderDrafts = false")

    withClue("findOlderDrafts feature flag should be true by default in application.conf:") {
      findOlderDraftsSetToFalse mustBe true
    }

    withClue("FeatureSwitches.findOlderDrafts should return false if environment variable not set") {
      sys.props.get("feature.findOlderDrafts") mustBe None
      utils.ATEDFeatureSwitches.findOlderDrafts().enabled mustBe false
    }
  }

  "deleteOlderDrafts feature flag should be false by default" in {
    val deleteOlderDraftsSetToFalse = applicationConfFileContents.contains("deleteOlderDrafts = false")

    withClue("deleteOlderDrafts feature flag should be false by default in application.conf:") {
      deleteOlderDraftsSetToFalse mustBe true
    }

    withClue("FeatureSwitches.deleteOlderDrafts should return false if environment variable not set") {
      sys.props.get("feature.deleteOlderDrafts") mustBe None
      utils.ATEDFeatureSwitches.deleteOlderDrafts().enabled mustBe false
    }
  }
}

