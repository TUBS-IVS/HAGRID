package hagrid.hannover.pipeline;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Read the shipped scenario from the repository, including from a Maven module directory. */
public final class ScenarioExample {
  private ScenarioExample() {}

  public static String read() throws IOException {
    for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
      Path example = dir.resolve("docs/superpowers/plans/2026-12-23-hagrid-scenario.example.json");
      if (Files.isRegularFile(example)) return Files.readString(example);
    }
    throw new IOException("Missing Hannover scenario example");
  }
}
