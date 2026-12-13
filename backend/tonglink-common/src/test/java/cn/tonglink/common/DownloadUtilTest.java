/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.ContentDisposition;

class DownloadUtilTest {

    @Test
    void 中文文件名按RFC5987编码且只含ASCII字符() {
        String header = DownloadUtil.attachment("产线OEE日报.json");

        // 整个头值必须是纯 ASCII，否则 Tomcat 会丢弃该响应头（历史缺陷）
        assertThat(header).matches("\\p{ASCII}*");
        assertThat(header).contains("filename*=UTF-8''");
        assertThat(header).contains("%E4%BA%A7"); // “产”的 UTF-8 百分号编码

        // 浏览器解析后应还原成原始文件名
        ContentDisposition parsed = ContentDisposition.parse(header);
        assertThat(parsed.getFilename()).isEqualTo("产线OEE日报.json");
    }

    @Test
    void 纯ASCII文件名仍可正常下载() {
        String header = DownloadUtil.attachment("flow.json");
        assertThat(header).contains("flow.json");
        assertThat(ContentDisposition.parse(header).getFilename()).isEqualTo("flow.json");
    }

    @Test
    void 空文件名使用默认名称() {
        assertThat(DownloadUtil.attachment("")).contains("download");
        assertThat(DownloadUtil.attachment(null)).contains("download");
    }
}
