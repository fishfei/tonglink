/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.common;

import java.nio.charset.StandardCharsets;
import org.springframework.http.ContentDisposition;

/**
 * 文件下载响应头工具。
 *
 * <p>HTTP 头只能承载 ISO-8859-1 字符，把中文直接拼进 {@code filename*=UTF-8''}
 * 会被 Tomcat 判为非法并整条丢弃，导致浏览器拿不到文件名。这里统一按 RFC 6266
 * 生成响应头：非 ASCII 名称编码为 {@code filename*=UTF-8''...}（RFC 5987 百分号编码），
 * 同时附带纯 ASCII 的 {@code filename} 回退值，兼顾各类浏览器与代理。</p>
 */
public final class DownloadUtil {

    private DownloadUtil() {
    }

    /** 生成附件下载的 Content-Disposition 头值，文件名按 UTF-8 正确编码。 */
    public static String attachment(String filename) {
        String safe = filename == null || filename.isBlank() ? "download" : filename;
        return ContentDisposition.attachment()
                .filename(safe, StandardCharsets.UTF_8)
                .build()
                .toString();
    }
}
