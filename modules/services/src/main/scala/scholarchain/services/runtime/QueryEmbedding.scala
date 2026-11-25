package scholarchain.services.runtime

import scala.util.control.NonFatal

import scholarchain.rag.embedding.{QueryEmbedder, VoyageApiKey}

/**
 * The query embedder of query-api and the query worker: rag's configured embedding client
 * (`EmbeddingClients.fromConfig(config, credentials, env)` in deployments), so query embedding uses
 * the same provider and model version as embed-work. Only the two processes that run the workflow
 * open it; jobs-api, evidence-api, explain-api and graph-api never do, so they never need the
 * Voyage API key (see [[Composition.service]]).
 *
 * Opening it is a startup step like every other: a Left (a missing or empty
 * `SCHOLARCHAIN_VOYAGE_API_KEY` under `models.embeddingProvider: voyage`, a Voyage attempt bound
 * above `storageRuntime.http.apiCallTimeoutMs`, a model configuration rag refuses) stops the
 * process before it listens, with exit status 1 (see `ServiceProcess`). rag's errors name the
 * variable and never quote its value; [[redact]] removes the value anyway (defence in depth) from
 * every startup reason the services log.
 */
object QueryEmbedding {

  /** The one variable the Voyage API key is read from (rag's [[VoyageApiKey.EnvVar]]). */
  val KeyVariable: String = VoyageApiKey.EnvVar

  /** What replaces the key's value in any text the services log or return. */
  val Redacted = "<redacted>"

  /**
   * Evaluates `opened` (the configured client and what closes it). A Left, or an exception (whose
   * message is never used: only its class name), becomes a startup reason prefixed with
   * `query embedder: ` with the key's value removed.
   */
  def open(env: Map[String, String])(
      opened: => Either[String, (QueryEmbedder, AutoCloseable)]
  ): Either[String, (QueryEmbedder, AutoCloseable)] = {
    val result =
      try opened
      catch {
        case NonFatal(e) =>
          Left(s"the embedding client could not be opened (${e.getClass.getName})")
      }
    result.left.map(e => "query embedder: " + redact(e, env))
  }

  /**
   * `text` with every occurrence of the Voyage API key's value in `env` (as given and with
   * surrounding whitespace removed, the form rag uses) replaced by [[Redacted]]. Unchanged when the
   * variable is unset or blank.
   */
  def redact(text: String, env: Map[String, String]): String =
    env.get(KeyVariable) match {
      case None => text
      case Some(raw) =>
        val forms = Vector(raw, raw.strip()).filter(_.trim.nonEmpty).distinct.sortBy(-_.length)
        forms.foldLeft(text)((t, v) => t.replace(v, Redacted))
    }
}
