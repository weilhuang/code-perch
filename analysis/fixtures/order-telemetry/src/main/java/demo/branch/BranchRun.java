package demo.branch;

import java.io.InputStream;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import jdk.jfr.*;

public final class BranchRun {
    @Name("demo.CodePerchFixtureBranch")
    static final class Point extends Event {
        Class<?> definition;
        String sourceSha;
        String classSha;
        int protocol;
    }

    private static String sourceSha;
    private static String classSha;

    public static int mark(int value) {
        var point = new Point();
        point.protocol = 1;
        point.definition = BranchPolicy.class;
        point.sourceSha = sourceSha;
        point.classSha = classSha;
        point.commit();
        return value;
    }

    public static void main(String[] args) throws Exception {
        if ((args.length != 2 && !(args.length == 3 && args[2].equals("--no-redefinition-events")))
                || !args[1].matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException(
                    "Expected a new directory and source digest; optional --no-redefinition-events");
        var root = Files.createDirectory(Path.of(args[0]));
        sourceSha = args[1];
        try (var recording = new Recording()) {
            recording.enable("jdk.ClassDefine").withoutStackTrace();
            recording.enable("jdk.ActiveSetting");
            recording.enable("jdk.DataLoss");
            if (args.length == 2) recording.enable("jdk.ClassRedefinition").withoutStackTrace();
            recording.enable(Point.class).withStackTrace();
            recording.start();
            try (InputStream in = BranchPolicy.class.getResourceAsStream("BranchPolicy.class")) {
                classSha =
                        HexFormat.of()
                                .formatHex(
                                        MessageDigest.getInstance("SHA-256")
                                                .digest(in.readAllBytes()));
            }
            int[] results = {
                BranchPolicy.choose(-1),
                BranchPolicy.choose(0),
                BranchPolicy.choose(2),
                BranchPolicy.shared(0, true),
                BranchPolicy.shared(1, false)
            };
            recording.stop();
            recording.dump(root.resolve("branches.jfr"));
            System.out.println(java.util.Arrays.toString(results));
        }
    }
}
