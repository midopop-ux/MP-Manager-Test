package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;
import android.system.Os;
import android.system.StructStat;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import io.github.abdurazaaqmohammed.privilege.api.PrivilegeManager;
import io.github.abdurazaaqmohammed.util.io.SafFs;

/**
 * Writes a staged standalone {@code resources.arsc} back over its source file
 * when an editor exits.
 *
 * <p>Handles four hazards safely: same-file (including symlink/bind-mount
 * aliases checked via {@code Os.lstat}), Storage Access Framework {@code saf:}
 * paths, root/Shizuku staging files via {@link PrivilegeManager.Staging}, and
 * regular local files replaced atomically via a sibling temp file with a
 * privileged copy fallback when direct I/O fails.</p>
 */
public final class ArscWriteBack {

    private ArscWriteBack() {
    }

    /**
     * Copies {@code staged} over the file addressed by {@code sourceFilePath}.
     */
    public static void writeBack(Context context, File staged, String sourceFilePath) throws IOException {
        if (staged != null && sourceFilePath != null
                && isSameFile(staged, new File(sourceFilePath))) {
            return;
        }
        if (staged == null) throw new IOException("Nothing to write back: no staged file");
        if (sourceFilePath == null) throw new IOException("Nothing to write back: no source path");
        if (!staged.isFile()) {
            throw new IOException("Staged file does not exist: " + staged.getAbsolutePath());
        }

        if (SafFs.isSafPath(sourceFilePath)) {
            SafFs.writeBack(staged, sourceFilePath);
            return;
        }
        if (context != null && PrivilegeManager.Staging.isStagingFile(context, staged)) {
            PrivilegeManager.Staging.writeBack(context, staged, sourceFilePath);
            return;
        }

        File source = new File(sourceFilePath);
        Path target = source.toPath();
        Path temp = null;
        try {
            Path parent = source.getAbsoluteFile().toPath().getParent();
            if (parent == null) {
                throw new IOException("Source has no parent directory: " + sourceFilePath);
            }
            temp = Files.createTempFile(parent, source.getName() + ".tmp-writeback-", ".tmp");
            Files.copy(staged.toPath(), temp, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
        } catch (IOException directFailure) {
            if (context == null) throw directFailure;
            try {
                PrivilegeManager.Files.copyFile(context, staged.getAbsolutePath(), sourceFilePath, true);
            } catch (Throwable privilegedFailure) {
                throw directFailure;
            }
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException | RuntimeException ignored) {
                }
            }
        }
    }

    /**
     * Same-file test via canonical equality plus best-effort {@code Os.lstat}
     * device/inode matching for bind-mount aliases.
     */
    private static boolean isSameFile(File a, File b) {
        try {
            if (a.getCanonicalPath().equals(b.getCanonicalPath())) return true;
        } catch (IOException | RuntimeException ignored) {
        }
        try {
            if (a.exists() && b.exists()) {
                StructStat statA = Os.lstat(a.getAbsolutePath());
                StructStat statB = Os.lstat(b.getAbsolutePath());
                if (statA != null && statB != null
                        && statA.st_dev == statB.st_dev && statA.st_ino == statB.st_ino) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
