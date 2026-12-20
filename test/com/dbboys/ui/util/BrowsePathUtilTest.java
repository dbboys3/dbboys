package com.dbboys.ui.util;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.io.File;

public class BrowsePathUtilTest {

    @Test
    public void defaultDesktopDirectoryPointsToExistingDesktopOrHomeFallback() {
        File dir = BrowsePathUtil.defaultDesktopDirectory();
        Assert.assertNotNull(dir, "default browse directory non-null");
        Assert.assertTrue(dir.isAbsolute(), "default browse directory is absolute");
        File expectedDesktop = new File(System.getProperty("user.home"), "Desktop");
        if (expectedDesktop.isDirectory()) {
            Assert.assertEquals(expectedDesktop.getAbsolutePath(), dir.getAbsolutePath(), "desktop used when present");
        } else {
            Assert.assertEquals(new File(System.getProperty("user.home")).getAbsolutePath(), dir.getAbsolutePath(), "home fallback when no desktop");
        }
    }
}
