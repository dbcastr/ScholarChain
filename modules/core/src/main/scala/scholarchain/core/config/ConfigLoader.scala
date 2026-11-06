package scholarchain.core.config

import java.nio.charset.{CharacterCodingException, CodingErrorAction, StandardCharsets}
import java.nio.file.{Files, Path, Paths}
import java.nio.ByteBuffer

import scholarchain.core.ids.ContentHash

/**
 * Loads versioned configuration.
 *
 * Precedence (there is exactly one source per value):
 *   1. File selection: the explicit path argument if given, otherwise the path in the environment
 *      variable `SCHOLARCHAIN_CONFIG_FILE`. There is no default file and no classpath fallback.
 *   2. Values: literal values in the file, except that every `${SCHOLARCHAIN_...}` placeholder is
 *      replaced by that environment variable. A referenced variable that is unset or empty is an
 *      error; there are no placeholder defaults.
 *   3. Nothing else overrides a value: no system properties, no implicit environment overrides.
 * Environment-specific keys (buckets, endpoints, DynamoDB table names, IAM role ARNs, SQS queue
 * URLs, Region, account ID, environment name, model IDs, and the run IDs the services serve) must
 * be written as placeholders; a literal value for such a key is rejected by the typed section
 * readers. Conversely, versioned literal-only sections (`ragRuntime`, and `servicesRuntime` apart
 * from its six placeholder keys) reject any scalar that contained a placeholder, whole or partial:
 * their values are reviewed in the versioned file, never injected from the environment.
 */
object ConfigLoader {
  val ConfigFileEnvVar = "SCHOLARCHAIN_CONFIG_FILE"
  val SupportedConfigVersions: Set[String] = Set("scholarchain-config-v1")
  private val PlaceholderName = """SCHOLARCHAIN_[A-Z0-9_]+""".r

  /** A scalar that is exactly one placeholder, with no literal prefix, suffix, or padding. */
  private val WholePlaceholder = """\$\{SCHOLARCHAIN_[A-Z0-9_]+\}""".r

  /** Loads from the explicit path or `SCHOLARCHAIN_CONFIG_FILE`. `env` is usually `sys.env`. */
  def load(
      env: Map[String, String],
      explicitPath: Option[Path] = None
  ): Either[Vector[ConfigError], ConfigDocument] = {
    val path = explicitPath match {
      case Some(p) => Right(p)
      case None =>
        env.get(ConfigFileEnvVar).filter(_.trim.nonEmpty) match {
          case Some(p) => Right(Paths.get(p))
          case None =>
            Left(
              Vector(
                ConfigError("", s"no configuration file: pass a path or set $ConfigFileEnvVar")
              )
            )
        }
    }
    path.flatMap(p => readUtf8(p).flatMap(text => fromText(text, p.toString, env)))
  }

  /** Parses, resolves placeholders against `env`, and checks `configVersion`. */
  def fromText(
      text: String,
      sourceName: String,
      env: Map[String, String]
  ): Either[Vector[ConfigError], ConfigDocument] =
    ConfigYaml.parse(text, sourceName).flatMap { root =>
      val errors = Vector.newBuilder[ConfigError]
      val resolved = resolveMapping(root, "", env, errors)
      val errs = errors.result()
      if (errs.nonEmpty) Left(errs)
      else {
        val doc = new ConfigDocument(resolved, sourceName)
        doc.string("configVersion").flatMap { v =>
          if (SupportedConfigVersions.contains(v)) Right(doc)
          else
            Left(
              Vector(
                ConfigError(
                  "configVersion",
                  s"unsupported configVersion (supported: ${SupportedConfigVersions.toVector.sorted.mkString(", ")})"
                )
              )
            )
        }
      }
    }

  private def readUtf8(p: Path): Either[Vector[ConfigError], String] =
    try {
      val bytes = Files.readAllBytes(p)
      val dec = StandardCharsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
      Right(dec.decode(ByteBuffer.wrap(bytes)).toString)
    } catch {
      case _: CharacterCodingException =>
        Left(Vector(ConfigError("", s"$p is not valid UTF-8")))
      case e: java.io.IOException =>
        Left(Vector(ConfigError("", s"cannot read $p: ${e.getClass.getSimpleName}")))
    }

  private def resolveMapping(
      m: ConfigValue.Mapping,
      path: String,
      env: Map[String, String],
      errors: scala.collection.mutable.Builder[ConfigError, Vector[ConfigError]]
  ): ConfigValue.Mapping =
    ConfigValue.Mapping(m.entries.map { case (k, v) =>
      val p = if (path.isEmpty) k else s"$path.$k"
      k ->
        (v match {
          case mm: ConfigValue.Mapping => resolveMapping(mm, p, env, errors)
          case ConfigValue.Sequence(items) =>
            ConfigValue.Sequence(items.zipWithIndex.map { case (s, i) =>
              resolveScalar(s, s"$p[$i]", env, errors)
            })
          case s: ConfigValue.Scalar => resolveScalar(s, p, env, errors)
        })
    })

  private def resolveScalar(
      s: ConfigValue.Scalar,
      path: String,
      env: Map[String, String],
      errors: scala.collection.mutable.Builder[ConfigError, Vector[ConfigError]]
  ): ConfigValue.Scalar = {
    val text = s.text
    if (text.indexOf("${") < 0) s
    else {
      val out = new StringBuilder
      var i = 0
      var ok = true
      while (ok && i < text.length) {
        val start = text.indexOf("${", i)
        if (start < 0) {
          out.append(text.substring(i))
          i = text.length
        } else {
          out.append(text.substring(i, start))
          val end = text.indexOf('}', start + 2)
          if (end < 0) {
            errors += ConfigError(path, "unterminated ${ placeholder")
            ok = false
          } else {
            val name = text.substring(start + 2, end)
            if (!PlaceholderName.pattern.matcher(name).matches()) {
              errors += ConfigError(
                path,
                s"placeholder '$name' must match SCHOLARCHAIN_[A-Z0-9_]+ (no defaults)"
              )
              ok = false
            } else
              env.get(name) match {
                case Some(v) if v.nonEmpty => out.append(v)
                case _ =>
                  errors += ConfigError(path, s"environment variable $name is not set")
                  ok = false
              }
            i = end + 1
          }
        }
      }
      ConfigValue.Scalar(
        out.toString,
        s.quoted,
        fromEnvironment = WholePlaceholder.pattern.matcher(text).matches(),
        containsPlaceholder = true
      )
    }
  }
}

/** A resolved configuration document with typed accessors. */
final class ConfigDocument(val root: ConfigValue.Mapping, val sourceName: String) {

  def lookup(path: String): Option[ConfigValue] =
    path.split('.').toVector.foldLeft(Option(root: ConfigValue)) {
      case (Some(m: ConfigValue.Mapping), key) => m.get(key)
      case _ => None
    }

  def has(path: String): Boolean = lookup(path).isDefined

  private def missing(path: String) = Left(Vector(ConfigError(path, "required key is missing")))
  private def wrong(path: String, what: String) =
    Left(Vector(ConfigError(path, s"expected $what")))

  def scalar(path: String): Either[Vector[ConfigError], ConfigValue.Scalar] = lookup(path) match {
    case Some(s: ConfigValue.Scalar) => Right(s)
    case Some(_) => wrong(path, "a scalar value")
    case None => missing(path)
  }

  def string(path: String): Either[Vector[ConfigError], String] =
    scalar(path).flatMap { s =>
      if (s.text.trim.isEmpty) Left(Vector(ConfigError(path, "must not be empty")))
      else Right(s.text)
    }

  /**
   * A string that must come entirely from one environment placeholder (environment-specific
   * values). The scalar must be exactly `${SCHOLARCHAIN_...}`: a literal prefix or suffix such as
   * `"scholarchain-raw-${SCHOLARCHAIN_ENVIRONMENT}"` would hardcode part of the value and is
   * rejected.
   */
  def envString(path: String): Either[Vector[ConfigError], String] =
    scalar(path).flatMap { s =>
      if (!s.fromEnvironment)
        Left(
          Vector(
            ConfigError(
              path,
              "environment-specific value must be exactly one ${SCHOLARCHAIN_...} placeholder, with no literal text around it"
            )
          )
        )
      else if (s.text.trim.isEmpty) Left(Vector(ConfigError(path, "must not be empty")))
      else Right(s.text)
    }

  def int(path: String): Either[Vector[ConfigError], Int] =
    scalar(path).flatMap { s =>
      if (s.text.matches("-?[0-9]{1,9}")) Right(s.text.toInt) else wrong(path, "an integer")
    }

  def long(path: String): Either[Vector[ConfigError], Long] =
    scalar(path).flatMap { s =>
      if (s.text.matches("-?[0-9]{1,18}")) Right(s.text.toLong) else wrong(path, "an integer")
    }

  def double(path: String): Either[Vector[ConfigError], Double] =
    scalar(path).flatMap { s =>
      if (s.text.matches("-?[0-9]+(\\.[0-9]+)?([eE][-+]?[0-9]+)?")) Right(s.text.toDouble)
      else wrong(path, "a decimal number")
    }

  def boolean(path: String): Either[Vector[ConfigError], Boolean] =
    scalar(path).flatMap { s =>
      s.text match {
        case "true" => Right(true)
        case "false" => Right(false)
        case _ => wrong(path, "true or false")
      }
    }

  def stringList(path: String): Either[Vector[ConfigError], Vector[String]] =
    lookup(path) match {
      case Some(ConfigValue.Sequence(items)) => Right(items.map(_.text))
      case Some(_) => wrong(path, "a sequence")
      case None => missing(path)
    }

  /** A mapping of scalars as strings, in file order. */
  def stringMap(path: String): Either[Vector[ConfigError], Vector[(String, String)]] =
    lookup(path) match {
      case Some(ConfigValue.Mapping(entries)) =>
        val bad = entries.collect { case (k, v) if !v.isInstanceOf[ConfigValue.Scalar] => k }
        if (bad.nonEmpty) wrong(s"$path.${bad.head}", "a scalar value")
        else Right(entries.collect { case (k, s: ConfigValue.Scalar) => k -> s.text })
      case Some(_) => wrong(path, "a mapping")
      case None => missing(path)
    }

  /**
   * `sha256:<hex64>` of the canonical resolved configuration (keys sorted, one `path=value` line
   * each, values JSON-escaped). Recorded in run manifests; the hash reveals no value.
   */
  def canonicalHash: String = {
    val lines = Vector.newBuilder[String]
    def walk(v: ConfigValue, p: String): Unit = v match {
      case ConfigValue.Mapping(es) => es.sortBy(_._1).foreach { case (k, x) =>
          walk(x, if (p.isEmpty) k else s"$p.$k")
        }
      case ConfigValue.Sequence(items) =>
        lines += s"$p=[${items.map(i => ujson.Str(i.text).render()).mkString(",")}]"
      case ConfigValue.Scalar(t, _, _, _) => lines += s"$p=${ujson.Str(t).render()}"
    }
    walk(root, "")
    ContentHash.ofText(lines.result().mkString("", "\n", "\n"))
  }
}
