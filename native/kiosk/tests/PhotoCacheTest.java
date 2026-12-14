package app.smartramka;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class PhotoCacheTest {
  public static void main(String[] args) throws Exception {
    Path cache = Files.createTempDirectory("slides");
    List<String> album = new ArrayList<>();
    try {
      for (int i = 0; i < 200; i++) {
        String id = "slide-" + i;
        Files.write(cache.resolve(id + ".bin"), new byte[4096]);
        if (i < 20) album.add(id);
      }
      Files.createFile(cache.resolve("interrupted.tmp"));
      Files.createFile(cache.resolve("unrelated"));
      PhotoCache.prune(cache.toFile(), album);
      if (cache.toFile().list().length != 21 || !Files.exists(cache.resolve("unrelated")))
        throw new AssertionError("Only active slides and unrelated files should remain");
      for (String id : album) {
        if (Files.size(cache.resolve(id + ".bin")) != 4096) throw new AssertionError(id);
      }
      PhotoCache.prune(cache.toFile(), new ArrayList<>());
      if (cache.toFile().list().length != 1) throw new AssertionError("Palette mode retained photos");
      System.out.println("200 to 20 slides to palette passed");
    } finally {
      for (java.io.File file : cache.toFile().listFiles()) Files.delete(file.toPath());
      Files.delete(cache);
    }
  }
}
