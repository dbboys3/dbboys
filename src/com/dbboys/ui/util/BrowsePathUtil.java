package com.dbboys.ui.util;

import java.io.File;

public final class BrowsePathUtil {
    private BrowsePathUtil() {
    }

    /** 所有本地文件/目录浏览选择框统一的默认初始目录：桌面（桌面目录不存在时回退用户主目录）。 */
    public static File defaultDesktopDirectory() {
        String userHome = System.getProperty("user.home");
        File desktop = new File(userHome, "Desktop");
        if (desktop.isDirectory()) {
            return desktop;
        }
        return new File(userHome);
    }
}
