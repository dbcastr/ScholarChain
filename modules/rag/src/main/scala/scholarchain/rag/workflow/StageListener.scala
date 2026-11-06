package scholarchain.rag.workflow

/**
 * Progress of one [[CollaborationWorkflow]] run, for a job worker that reports the stage a query
 * has reached.
 *
 * `stageCompleted(stage, millis)` is called synchronously on the calling thread each time the
 * workflow ends a stage. Calls arrive in order and match the run's own stage timings one for one:
 * the same stage names and the same durations, in the same order. For a run whose audit record is
 * written by this run, they equal the audit's `stageTimings`. Stage names satisfy the `core`
 * `QueryAuditRecord.isStageName` rule (`[a-z][a-z0-9-]{0,63}`). The names are `query-planner`,
 * `researcher-resolver`, `collaboration-metrics`, `path-finder`, `community-analyst`,
 * `semantic-context`, `evidence-builder`, `answer-synthesis`, `claim-verification` and `audit`; a
 * run reports only the stages it reaches. `audit` is reported once the plan and bundle writes have
 * been attempted and before the audit record and the answer are written, so a worker learns the
 * final outcome from the value `run` returns, not from the listener.
 *
 * The listener is observational only. Any non-fatal exception it throws is caught, counted in
 * [[CollaborationWorkflow.stageListenerFailures]], and otherwise ignored, so it never changes the
 * result, the answer, the audit record or the error. Fatal throwables (VM errors, interrupts,
 * control throwables) are not caught. Because the call is synchronous, the time a listener takes
 * counts toward the next stage's duration and the workflow deadline, so a listener should only
 * record the stage (for example, a single store write that has its own bound).
 */
trait StageListener {
  def stageCompleted(stage: String, millis: Long): Unit
}

object StageListener {

  /** Ignores every stage. `CollaborationWorkflow.run(queryId, question, principalId)` uses it. */
  val NoOp: StageListener = new StageListener {
    def stageCompleted(stage: String, millis: Long): Unit = ()
  }
}
