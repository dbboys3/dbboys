package com.dbboys.infra.util;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.model.Connect;
import org.json.JSONArray;
import org.json.JSONObject;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public final class ConnectionPropertyUtil {
    private static final Logger log = LogManager.getLogger(ConnectionPropertyUtil.class);

    private ConnectionPropertyUtil() {
    }

    public static void applySupportedConnectionProperty(ConnectionService connectionService,
                                                        DatabasePlatformResolver platformResolver,
                                                        Connect connect,
                                                        String propName,
                                                        String propValue) {
        if (connectionService == null || platformResolver == null || connect == null) {
            return;
        }
        if (!supportsConnectionProperty(platformResolver, connect, propName)) {
            return;
        }
        connect.setProps(connectionService.modifyProps(connect, propName, propValue));
    }

    public static boolean supportsConnectionProperty(DatabasePlatformResolver platformResolver,
                                                     Connect connect,
                                                     String propName) {
        if (platformResolver == null || connect == null || propName == null || propName.isBlank()) {
            return false;
        }
        if (containsConnectionProperty(connect.getProps(), propName)) {
            return true;
        }
        DatabasePlatform platform = platformResolver.getPlatform(connect.getDbtype());
        return platform != null && containsConnectionProperty(platform.connection().defaultConnectionProps(), propName);
    }

    private static boolean containsConnectionProperty(String propsJson, String propName) {
        if (propsJson == null || propsJson.isBlank()) {
            return false;
        }
        try {
            JSONArray jsonArray = new JSONArray(propsJson);
            for (int i = 0; i < jsonArray.length(); i++) {
                JSONObject jsonObject = jsonArray.getJSONObject(i);
                if (propName.equalsIgnoreCase(jsonObject.optString("propName"))) {
                    return true;
                }
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        return false;
    }
}
