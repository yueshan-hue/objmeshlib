// Checks the tolerant directory walk used by ModelPreview.scan(): the sample library
// contains a directory Windows cannot open ("J.E.T." with a trailing dot), so the walk
// must skip that single entry instead of aborting.
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

public final class ScanProbe {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);

        List<Path> stream = new ArrayList<>();
        String streamError = "-";
        try (var walk = Files.walk(dir, 8)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".bbmodel"))
                    .forEach(stream::add);
        } catch (Exception e) {
            streamError = e.toString();
        }
        System.out.println("Files.walk      found=" + stream.size() + " error=" + streamError);

        List<Path> tree = new ArrayList<>();
        int[] failed = {0};
        Files.walkFileTree(dir, EnumSet.noneOf(FileVisitOption.class), 8, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".bbmodel")) {
                    tree.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                failed[0]++;
                System.out.println("  skipped: " + file + " (" + exc.getClass().getSimpleName() + ")");
                return FileVisitResult.CONTINUE;
            }
        });
        System.out.println("walkFileTree    found=" + tree.size() + " skippedEntries=" + failed[0]);

        Set<Path> a = new HashSet<>(stream);
        int missing = 0;
        for (Path p : tree) {
            if (!a.contains(p)) {
                missing++;
            }
        }
        System.out.println("only in tree (stream aborted early): " + missing);
    }
}
