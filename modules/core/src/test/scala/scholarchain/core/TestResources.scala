package scholarchain.core

import java.nio.charset.StandardCharsets

object TestResources {

  /** Reads a test resource as UTF-8, dropping one trailing newline. */
  def text(path: String): String = {
    val in = getClass.getResourceAsStream(path)
    if (in == null) throw new AssertionError(s"missing test resource $path")
    try {
      val s = new String(in.readAllBytes(), StandardCharsets.UTF_8)
      if (s.endsWith("\n")) s.dropRight(1) else s
    } finally in.close()
  }
}
