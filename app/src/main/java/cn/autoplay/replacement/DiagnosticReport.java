package cn.autoplay.replacement;

/**
 * 「导出诊断日志」的报告拼装。
 *
 * <p>纯字符串拼接、不碰 Android API，方便在自测里校验段落是否齐全——
 * 导出文件缺段落是排查时最致命的坑（用户以为拿到了全部信息）。
 */
final class DiagnosticReport {

    private DiagnosticReport() { }

    /**
     * 拼出完整报告。
     *
     * @param header   头部信息（时间、版本、机型等），由调用方提供
     * @param sections 各日志段落，按顺序输出
     */
    static String build(String header, Section... sections) {
        StringBuilder text = new StringBuilder();
        if (header != null && !header.isEmpty()) {
            text.append(header).append('\n');
        }
        if (sections != null) {
            for (Section section : sections) {
                if (section == null || section.title == null) continue;
                text.append('\n').append(separator(section.title)).append('\n');
                String body = section.body;
                text.append(body == null || body.trim().isEmpty()
                        ? "（无内容）" : body.trim()).append('\n');
            }
        }
        return text.toString();
    }

    private static String separator(String title) {
        StringBuilder line = new StringBuilder("==== ").append(title).append(" ");
        while (line.length() < 60) line.append('=');
        return line.toString();
    }

    /** 一段日志：标题 + 正文。正文为空时导出为「（无内容）」。 */
    static final class Section {
        final String title;
        final String body;

        Section(String title, String body) {
            this.title = title;
            this.body = body;
        }
    }
}
