// ScholarChain sbt plugins.
// Owner: build-engineer decides which plugins exist and how they are configured;
// dependency-updater owns the version strings (constitution section 3, shared-file splits).
// Every version is an exact release literal that mirrors Versions.sbtPlugins in
// project/Versions.scala; checkBuildPolicy fails on a missing, different, or floating version.

// Formatting (fmt, check). Dialects are configured in .scalafmt.conf.
addSbtPlugin("org.scalameta" % "sbt-scalafmt" % "2.6.2")

// Fat jars for EMR job artifacts (packageJobs) and the services image (dockerLocal).
addSbtPlugin("com.eed3si9n" % "sbt-assembly" % "2.5.0")

// Cross-builds core for Scala 3 (primary) and Scala 2.12 (consumed by the Spark job) as two
// projects in one build, so both variants compile and test in every `sbt check`.
addSbtPlugin("com.eed3si9n" % "sbt-projectmatrix" % "0.11.0")
