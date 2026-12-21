package com.gamma.dualfile;

import java.io.File;

/** 一个对外暴露的根：key 只出现在 URL 里，label 给人看。 */
final class WebRoot {
    final String key;
    final String label;
    final File dir;

    WebRoot(String key, String label, File dir) {
        this.key = key;
        this.label = label;
        this.dir = dir;
    }
}
