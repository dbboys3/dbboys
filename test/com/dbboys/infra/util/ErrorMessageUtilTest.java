package com.dbboys.infra.util;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class ErrorMessageUtilTest {

    @Test
    public void keepsMessagesAtOrBelowLimit() {
        String message = "错".repeat(ErrorMessageUtil.MAX_DIALOG_MESSAGE_LENGTH);
        Assert.assertEquals(message, ErrorMessageUtil.truncateForDialog(message),
                "100 characters remain unchanged");
    }

    @Test
    public void appendsEllipsisAfterOneHundredCharacters() {
        String message = "错".repeat(ErrorMessageUtil.MAX_DIALOG_MESSAGE_LENGTH + 1);
        String expected = "错".repeat(ErrorMessageUtil.MAX_DIALOG_MESSAGE_LENGTH) + "...";
        Assert.assertEquals(expected, ErrorMessageUtil.truncateForDialog(message),
                "long messages keep 100 characters and add ellipsis");
    }

    @Test
    public void preservesNullAndEmptyMessages() {
        Assert.assertEquals("", ErrorMessageUtil.truncateForDialog(null), "null becomes empty");
        Assert.assertEquals("", ErrorMessageUtil.truncateForDialog(""), "empty remains empty");
    }
}
