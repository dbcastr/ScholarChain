package scholarchain.spark.io

import java.nio.charset.StandardCharsets

import scala.util.control.NonFatal

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.Path

/**
 * Small-file reads and writes against the Hadoop FileSystem the Spark session is configured with.
 *
 * Why the FileSystem API and not `java.nio.file`: the job must run unchanged on EMR, where every
 * path is a URI (`s3://`, `hdfs://`) rather than a local file. Every path in this job is therefore
 * a URI handled by the cluster's FileSystem implementation; nothing here assumes a local disk.
 *
 * Only run manifests, dataset manifests, load manifests and reports go through here: they are
 * single small documents written by the driver. Record data is always written by Spark writers from
 * executors.
 */
final class PathIo(conf: Configuration) extends Serializable {

  def path(parent: String, child: String): String = new Path(new Path(parent), child).toString

  def exists(p: String): Boolean = {
    val hp = new Path(p)
    hp.getFileSystem(conf).exists(hp)
  }

  def readText(p: String): Either[String, String] = {
    val hp = new Path(p)
    try {
      val fs = hp.getFileSystem(conf)
      val in = fs.open(hp)
      try Right(new String(in.readAllBytes(), StandardCharsets.UTF_8))
      finally in.close()
    } catch {
      case NonFatal(e) => Left(s"cannot read $p: ${e.getClass.getSimpleName}: ${e.getMessage}")
    }
  }

  /** Writes `text`, creating parents. Overwrites: callers own idempotency (see [[writeOnce]]). */
  def writeText(p: String, text: String): Unit = {
    val hp = new Path(p)
    val fs = hp.getFileSystem(conf)
    Option(hp.getParent).foreach { parent =>
      val _ = fs.mkdirs(parent)
    }
    val out = fs.create(hp, true)
    try out.write(text.getBytes(StandardCharsets.UTF_8))
    finally out.close()
  }

  /**
   * Writes `text` unless the file already holds exactly it. A run directory is content-addressed by
   * its run ID, so an existing file with different bytes means two different runs claimed one run
   * ID: that is an error, and nothing is overwritten.
   */
  def writeOnce(p: String, text: String): Either[String, Unit] =
    if (!exists(p)) Right(writeText(p, text))
    else
      readText(p).flatMap { existing =>
        if (existing == text) Right(())
        else Left(s"$p exists with different content; refusing to overwrite")
      }

  /** Lists the immediate children of a directory (sorted), or an empty vector when absent. */
  def listChildren(p: String): Vector[String] = {
    val hp = new Path(p)
    val fs = hp.getFileSystem(conf)
    if (!fs.exists(hp)) Vector.empty
    else fs.listStatus(hp).toVector.map(_.getPath.toString).sorted
  }
}
