package cn.geoair.tools.image;

/** 普通图片的公开输出格式；JPG 与 JPEG 使用同一个枚举值。 */
public enum GirImageFormat {
    PNG("png", "png", "image/png"),
    JPEG("jpeg", "jpg", "image/jpeg");

    private final String canonicalName;
    private final String extension;
    private final String mimeType;

    GirImageFormat(String canonicalName, String extension, String mimeType) {
        this.canonicalName = canonicalName;
        this.extension = extension;
        this.mimeType = mimeType;
    }

    public String getCanonicalName() { return canonicalName; }
    public String getExtension() { return extension; }
    public String getMimeType() { return mimeType; }
}
