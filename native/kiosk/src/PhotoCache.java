package app.smartramka;

import java.io.File;
import java.util.HashSet;
import java.util.List;

final class PhotoCache {
  static void prune(File directory, List<String> active) {
    File[] files = directory.listFiles();
    if (files == null) return;
    HashSet<String> keep = new HashSet<>();
    for (String id : active) keep.add(id + ".bin");
    for (File file : files) {
      String name = file.getName();
      if ((name.endsWith(".tmp") || name.endsWith(".bin") && !keep.contains(name)) && file.isFile()) {
        file.delete();
      }
    }
  }
}
