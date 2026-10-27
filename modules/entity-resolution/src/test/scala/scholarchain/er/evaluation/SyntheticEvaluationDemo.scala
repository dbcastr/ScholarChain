package scholarchain.er.evaluation

/**
 * Prints the evaluation report over the SYNTHETIC FIXTURE world (NOT GOLD). Test scope only:
 * `sbt "entityResolution/Test/runMain scholarchain.er.evaluation.SyntheticEvaluationDemo"`.
 */
object SyntheticEvaluationDemo {
  def main(args: Array[String]): Unit = {
    val per = args.headOption.flatMap(_.toIntOption).getOrElse(10)
    val s = SyntheticEvaluation.setup(per)
    val r = SyntheticEvaluation.report(s)
    val byCat = s.world.groupBy(_.category).toVector.sortBy(_._1).map { case (c, ps) =>
      val ds = ps.map(p => s.decisions.find(_.candidateId == p.candidate.candidateId).get)
      val outcomes = ds.groupBy(_.outcome.wire).toVector.sortBy(_._1).map { case (o, v) =>
        s"$o=${v.size}"
      }.mkString(" ")
      f"  $c%-34s truth=${if (ps.head.isMatch) "MATCH" else "NON_MATCH"}%-9s $outcomes"
    }
    println("SYNTHETIC FIXTURE EVALUATION - NOT GOLD METRICS")
    println(s"pairs=${s.world.size} (per category $per)")
    byCat.foreach(println)
    println(r.json.render(indent = 2))
  }
}
