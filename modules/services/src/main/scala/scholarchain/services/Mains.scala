package scholarchain.services

import scholarchain.services.runtime.{ServiceKind, ServiceProcess}

/*
 * The six process entry points of the one services image. Each ECS task definition names one of
 * them as the container command (for example `scholarchain.services.QueryApiMain`), so every API
 * and the worker deploys and scales independently. They are deliberately thin: all composition is
 * in `runtime.Composition` (tested with fakes) and `runtime.AwsRuntime` (the AWS adapters).
 */

object QueryApiMain {
  def main(args: Array[String]): Unit = ServiceProcess.runApi(ServiceKind.QueryApi)
}

object JobsApiMain {
  def main(args: Array[String]): Unit = ServiceProcess.runApi(ServiceKind.JobsApi)
}

object EvidenceApiMain {
  def main(args: Array[String]): Unit = ServiceProcess.runApi(ServiceKind.EvidenceApi)
}

object GraphApiMain {
  def main(args: Array[String]): Unit = ServiceProcess.runApi(ServiceKind.GraphApi)
}

object ExplainApiMain {
  def main(args: Array[String]): Unit = ServiceProcess.runApi(ServiceKind.ExplainApi)
}

object QueryWorkerMain {
  def main(args: Array[String]): Unit = ServiceProcess.runWorker()
}
