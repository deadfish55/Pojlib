package pojlib.util;

import android.app.Activity;
import android.content.Context;

public class Constants {

    public static final String MOJANG_META_URL = "https://piston-meta.mojang.com";

    public static final String MOJANG_RESOURCES_URL = "https://resources.download.minecraft.net";

    public static final String FABRIC_META_URL = "https://meta.fabricmc.net/v2";

    public static final String QUILT_META_URL = "https://meta.quiltmc.org/v3";

    public static final String FORGE_MAVEN_URL = "https://maven.minecraftforge.net";

    public static final String FORGE_MAVEN_METADATA_URL = FORGE_MAVEN_URL + "/net/minecraftforge/forge/maven-metadata.xml";

    public static final String FORGE_PROMOTIONS_URL = "https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json";

    public static final String OAUTH_TOKEN_URL = "https://login.live.com/oauth20_token.srf";

    public static final String XBL_AUTH_URL = "https://user.auth.xboxlive.com/user/authenticate";

    public static final String XSTS_AUTH_URL = "https://xsts.auth.xboxlive.com/xsts/authorize";

    public static final String MC_LOGIN_URL = "https://api.minecraftservices.com/authentication/login_with_xbox";

    public static final String MC_STORE_URL = "https://api.minecraftservices.com/entitlements/mcstore";

    public static final String MC_PROFILE_URL = "https://api.minecraftservices.com/minecraft/profile";

    public static final String MINOTAR_URL = "https://minotar.net";
    public static final String GIT_BRANCH = "QuestCraft-6.0.0";
    public static String USER_HOME;

    public static void initConstants(Activity activity) {
        initConstants((Context) activity);
    }

    public static void initConstants(Context context) {
        USER_HOME = context.getExternalFilesDir(null).getAbsolutePath();
    }
}