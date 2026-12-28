package dev.tanner.jizhu;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.function.Consumer;

final class Rime {
    static final int BACKSPACE = 0xff08;
    static final int LEFT = 0xff51;
    static final int RIGHT = 0xff53;
    static final int PREVIOUS = 0xff55;
    static final int NEXT = 0xff56;
    static final State IDLE = new State("", "", "", new String[0], false, false, "", "", "");

    record State(String input, String preedit, String commit, String[] words, boolean previous, boolean next,
                 String hint, String kind, String spelling) {
        boolean active() { return !input.isEmpty(); }

        boolean recordable(String typed) {
            if (typed.isEmpty() || commit.isEmpty() || typed.equalsIgnoreCase(commit)) return false;
            return !kind.equals("english") || commit.matches("[A-Za-z]+");
        }

        boolean spaceSelectsCandidate(boolean chinese) {
            return chinese && words.length > 0;
        }

        State editRaw(int key) {
            String raw = input;
            if (key == BACKSPACE) {
                if (!active()) return this;
                raw = input.substring(0, input.length() - 1);
            } else if ((key >= 'a' && key <= 'z') || (key >= 'A' && key <= 'Z')) {
                raw += (char) key;
            } else if (key == '\'') {
                if (input.endsWith("'")) return this;
                raw += '\'';
            } else {
                return this;
            }
            return new State(raw, raw, "", IDLE.words(), false, false, "", "", "");
        }
    }

    private static String version;

    static void prepare(Context context, Consumer<String> onReady) {
        var main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                String result = initialize(context);
                main.post(() -> onReady.accept(result));
            } catch (IOException | LinkageError error) {
                Log.e("Jizhu", "Cannot initialize Rime", error);
                main.post(() -> onReady.accept(null));
            }
        }, "jizhu-rime").start();
    }

    private static synchronized String initialize(Context context) throws IOException {
        if (version != null) return version;
        System.loadLibrary("jizhu");
        File profile = new File(context.getFilesDir(), "rime");
        File shared = new File(profile, "shared");
        Files.createDirectories(shared.toPath());
        File marker = new File(profile, "schema-1.2-" + BuildConfig.VERSION_CODE);
        boolean deploy = !marker.isFile()
                || !new File(profile, "build/jizhu.table.bin").isFile()
                || !new File(profile, "build/jizhu_private.schema.yaml").isFile();
        if (deploy) {
            for (String file : context.getAssets().list("rime")) {
                try (InputStream stream = context.getAssets().open("rime/" + file)) {
                    Files.copy(stream, new File(shared, file).toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        version = open(shared.getPath(), profile.getPath(), deploy);
        if (version == null) throw new IOException("Failed to open jizhu schema");
        JizhuEventReporter.get(context).restoreSelections();
        if (deploy) marker.createNewFile();
        return version;
    }

    private static native String open(String shared, String profile, boolean deploy);
    static native boolean clear(boolean english, boolean noLearning);
    static native void setEnglishMode(boolean english);
    static native State setHabits(byte[][] triples);
    static native void remember(String spelling, byte[] text);
    static native State step(int key, int selection);
}
