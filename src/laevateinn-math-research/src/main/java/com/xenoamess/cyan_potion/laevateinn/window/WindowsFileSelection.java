package com.xenoamess.cyan_potion.laevateinn.window;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.nfd.NFDFilterItem;

import java.io.File;

import static org.lwjgl.util.nfd.NativeFileDialog.*;

/** Read a shell path set without AWT's fixed-size selection buffer. Caller owns NFD and the stack. */
final class WindowsFileSelection {
    private WindowsFileSelection() {}

    static File[] multiple(MemoryStack stack, NFDFilterItem.Buffer filters) {
        var output = stack.callocPointer(1);
        int status = NFD_OpenDialogMultiple(output, filters, (CharSequence) null);
        if (status == NFD_CANCEL) return new File[0];
        long set = output.get(0);
        if (status != NFD_OKAY || set == 0) throw new IllegalStateException();
        try {
            var count = stack.callocInt(1);
            if (NFD_PathSet_GetCount(set, count) != NFD_OKAY || count.get(0) <= 0) {
                throw new IllegalStateException();
            }
            var files = new File[count.get(0)];
            var path = stack.callocPointer(1);
            for (int i = 0; i < files.length; i++) {
                path.put(0, 0);
                if (NFD_PathSet_GetPath(set, i, path) != NFD_OKAY || path.get(0) == 0) {
                    throw new IllegalStateException();
                }
                try {
                    files[i] = new File(MemoryUtil.memUTF8(path.get(0)));
                } finally {
                    NFD_PathSet_FreePath(path.get(0));
                }
            }
            return files;
        } finally {
            NFD_PathSet_Free(set);
        }
    }
}
