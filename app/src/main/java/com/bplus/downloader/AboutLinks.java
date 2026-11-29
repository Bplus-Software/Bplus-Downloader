package com.bplus.downloader;

/** Fixed links shown on the About page. */
public final class AboutLinks {
    private AboutLinks() {}

    public static final String EMAIL = "mailto:basem.sadoun@gmail.com";
    public static final String FACEBOOK = "https://www.facebook.com/share/1Dc1WUNHUF/";
    public static final String YOUTUBE = "https://youtube.com/@basem.sadoun";
    public static final String GITHUB_ORG = "https://github.com/Bplus-Software";

    /** name, repo url (same order as the other B+ apps). */
    public static final String[][] APPS = {
            {"B+ Media Player", "https://github.com/Bplus-Software/Bplus-media-player"},
            {"B+ Offline Share", "https://github.com/Bplus-Software/Bplus-Offline-Share"},
            {"B+ Windows Tweaks", "https://github.com/Bplus-Software/Bplus-windows-tweaks"},
            {"B+ CAD Tools", "https://github.com/Bplus-Software/Bplus-Cad-Tools"},
            {"B+ Downloader", "https://github.com/Bplus-Software/Bplus-Downloader"},
    };
}
