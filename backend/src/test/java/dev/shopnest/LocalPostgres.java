package dev.shopnest;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Runs a real PostgreSQL 17 on localhost for development, without Docker or an installer. Data stays
 * in the given directory between runs. scripts/dev.py starts this.
 */
public final class LocalPostgres {
  private LocalPostgres() {}

  public static void main(String[] args) throws Exception {
    Path data = Path.of(args[0]).toAbsolutePath();
    EmbeddedPostgres postgres = EmbeddedPostgres.builder()
        .setPort(Integer.parseInt(args[1]))
        .setDataDirectory(data)
        .setCleanDataDirectory(false)
        .setPGStartupWait(Duration.ofSeconds(60))
        .start();
    System.out.println("LOCAL POSTGRES READY");
    // The parent process closes our input to ask for a clean shutdown.
    while (System.in.read() != -1) {
      // Ignore anything typed.
    }
    postgres.close();
  }
}
