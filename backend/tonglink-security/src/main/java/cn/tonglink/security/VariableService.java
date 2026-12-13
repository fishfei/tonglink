/*
 * SPDX-License-Identifier: MIT
 * Copyright (c) 2026 TongLink Studio Contributors
 */
package cn.tonglink.security;

import cn.tonglink.common.ApiException;
import cn.tonglink.common.Codes;
import cn.tonglink.common.IdUtil;
import cn.tonglink.model.entity.Variable;
import cn.tonglink.repository.MetaRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 变量业务逻辑：变量列表、增删改。
 *
 * <p>事务边界统一放在本 Service；Controller 不再直接访问 Repository。
 * 变量值按项目约定以明文存储与返回，{@code scope} 为逗号分隔的项目 ID，
 * {@code all} 表示全部项目可用。</p>
 */
@Service
public class VariableService {

    private final MetaRepository repo;

    public VariableService(MetaRepository repo) {
        this.repo = repo;
    }

    /** 变量列表，值原样返回明文。 */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Variable v : repo.variables()) {
            result.add(view(v));
        }
        return result;
    }

    /** 新建变量。 */
    @Transactional
    public Map<String, Object> create(Map<String, Object> body) {
        String now = repo.now();
        Variable v = new Variable(
                str(body.get("id"), IdUtil.prefix("V")),
                str(body.get("name"), ""),
                str(body.get("key"), ""),
                str(body.get("env"), "prod"),
                str(body.get("value"), ""),
                str(body.get("scope"), "global"),
                str(body.get("description"), ""),
                now,
                now);
        repo.saveVariable(v);
        return view(v);
    }

    /** 更新变量；请求体中不带 value 才表示保持原值，带空串表示显式清空。 */
    @Transactional
    public Map<String, Object> update(String id, Map<String, Object> body) {
        Variable old = repo.variable(id);
        if (old == null) {
            throw new ApiException(Codes.NOT_FOUND, "变量不存在");
        }
        String value = body.containsKey("value")
                ? String.valueOf(body.get("value") == null ? "" : body.get("value"))
                : nullToEmpty(old.valueCipher());
        Variable v = new Variable(id,
                str(body.get("name"), old.name()),
                str(body.get("key"), old.key()),
                str(body.get("env"), old.env()),
                value,
                str(body.get("scope"), old.scope()),
                str(body.get("description"), nullToEmpty(old.description())),
                old.createdAt(),
                repo.now());
        repo.updateVariable(v);
        return view(v);
    }

    /** 删除变量。 */
    @Transactional
    public void delete(String id) {
        repo.deleteVariable(id);
    }

    /** 变量视图：值就是数据库里保存的明文。 */
    private Map<String, Object> view(Variable v) {
        String value = nullToEmpty(v.valueCipher());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", v.id());
        out.put("name", nullToEmpty(v.name()));
        out.put("key", nullToEmpty(v.key()));
        out.put("env", nullToEmpty(v.env()));
        out.put("scope", nullToEmpty(v.scope()));
        out.put("value", value);
        out.put("description", nullToEmpty(v.description()));
        out.put("updatedAt", nullToEmpty(v.updatedAt()));
        return out;
    }

    private static String str(Object value, String fallback) {
        return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
