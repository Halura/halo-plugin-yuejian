package xyz.tuchuan.yuejian.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * T5: role-templates.yaml 权限边界与 RBAC 防回归单测。
 *
 * <p>核心约束（FOLLOWUP_PLAN.md §4 T5）：
 * <ul>
 *   <li>1. 凡带 aggregate-to-anonymous / aggregate-to-authenticated 标签的模板及其 dependencies，
 *          rules 中不得出现 apiGroup yuejian.tuchuan.xyz，也不得有 * 形式的 apiGroups 或 resources；</li>
 *   <li>2. public 模板规则做精确快照：只允许 api.yuejian.tuchuan.xyz 下 books / annotations / summaries 的 get / list。</li>
 * </ul>
 */
class RoleTemplatesYamlTest {

    private static final String YAML_PATH = "/extensions/role-templates.yaml";
    private static final String LABEL_AGGREGATE_ANONYMOUS =
            "rbac.authorization.halo.run/aggregate-to-anonymous";
    private static final String LABEL_AGGREGATE_AUTHENTICATED =
            "rbac.authorization.halo.run/aggregate-to-authenticated";
    private static final String ANNOTATION_DEPENDENCIES =
            "rbac.authorization.halo.run/dependencies";

    private static final String PRIVATE_CR_GROUP = "yuejian.tuchuan.xyz";
    private static final String PUBLIC_API_GROUP = "api.yuejian.tuchuan.xyz";

    private static List<Map<String, Object>> roles;
    private static Map<String, Map<String, Object>> roleByName;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void loadYaml() {
        Yaml yaml = new Yaml();
        try (InputStream in = RoleTemplatesYamlTest.class.getResourceAsStream(YAML_PATH)) {
            assertNotNull(in, "role-templates.yaml 必须存在于 classpath " + YAML_PATH);
            Iterable<Object> loaded = yaml.loadAll(in);
            roles = new ArrayList<>();
            roleByName = new HashMap<>();
            for (Object obj : loaded) {
                if (obj instanceof Map<?, ?> map) {
                    Map<String, Object> doc = (Map<String, Object>) map;
                    roles.add(doc);
                    Map<String, Object> metadata = (Map<String, Object>) doc.get("metadata");
                    if (metadata != null && metadata.containsKey("name")) {
                        roleByName.put((String) metadata.get("name"), doc);
                    }
                }
            }
        } catch (Exception e) {
            throw new RuntimeException("加载 role-templates.yaml 失败", e);
        }
        assertFalse(roles.isEmpty(), "role-templates.yaml 中必须包含至少一个角色定义");
    }

    @Test
    @DisplayName("聚合至匿名或已认证用户的角色模板及其依赖项，不得暴露私有 CR 组或 * 通配符")
    @SuppressWarnings("unchecked")
    void aggregatedTemplatesMustNotExposePrivateCrGroupOrWildcards() {
        Set<String> aggregatedRoleNames = new HashSet<>();

        for (Map<String, Object> role : roles) {
            Map<String, Object> metadata = (Map<String, Object>) role.get("metadata");
            if (metadata == null) {
                continue;
            }
            String roleName = (String) metadata.get("name");
            Map<String, Object> labels = (Map<String, Object>) metadata.get("labels");
            if (labels != null) {
                boolean isAggregatedToAnonymous = "true".equals(String.valueOf(labels.get(LABEL_AGGREGATE_ANONYMOUS)));
                boolean isAggregatedToAuth = "true".equals(String.valueOf(labels.get(LABEL_AGGREGATE_AUTHENTICATED)));
                if (isAggregatedToAnonymous || isAggregatedToAuth) {
                    aggregatedRoleNames.add(roleName);
                    // 收集依赖的角色名称
                    Map<String, Object> annotations = (Map<String, Object>) metadata.get("annotations");
                    if (annotations != null && annotations.containsKey(ANNOTATION_DEPENDENCIES)) {
                        Object depVal = annotations.get(ANNOTATION_DEPENDENCIES);
                        if (depVal instanceof List<?> depList) {
                            for (Object d : depList) {
                                aggregatedRoleNames.add(String.valueOf(d));
                            }
                        } else if (depVal instanceof String depStr) {
                            for (String d : depStr.split(",")) {
                                String trimmed = d.trim();
                                if (!trimmed.isEmpty()) {
                                    aggregatedRoleNames.add(trimmed);
                                }
                            }
                        }
                    }
                }
            }
        }

        assertFalse(aggregatedRoleNames.isEmpty(), "必须至少存在一个聚合给匿名或认证用户的模板 (如 public 模板)");

        for (String roleName : aggregatedRoleNames) {
            Map<String, Object> roleDoc = roleByName.get(roleName);
            if (roleDoc == null) {
                // 如果是系统既有内置角色引用，本 YAML 内未定义则跳过
                continue;
            }
            List<Map<String, Object>> rules = (List<Map<String, Object>>) roleDoc.get("rules");
            if (rules == null) {
                continue;
            }

            for (Map<String, Object> rule : rules) {
                List<String> apiGroups = toStringList(rule.get("apiGroups"));
                List<String> resources = toStringList(rule.get("resources"));

                // 1. rules 中不得出现 apiGroup yuejian.tuchuan.xyz
                assertFalse(
                        apiGroups.contains(PRIVATE_CR_GROUP),
                        String.format("聚合模板 [%s] 的 apiGroups 不得包含私有 CR 组 [%s]，实得: %s",
                                roleName, PRIVATE_CR_GROUP, apiGroups));

                // 2. apiGroups 不得有 * 通配符
                assertFalse(
                        apiGroups.contains("*"),
                        String.format("聚合模板 [%s] 的 apiGroups 不得包含通配符 [*]，实得: %s",
                                roleName, apiGroups));

                // 3. resources 不得有 * 通配符
                assertFalse(
                        resources.contains("*"),
                        String.format("聚合模板 [%s] 的 resources 不得包含通配符 [*]，实得: %s",
                                roleName, resources));
            }
        }
    }

    @Test
    @DisplayName("public 模板规则精确快照：只允许 api.yuejian.tuchuan.xyz 下 books / annotations / summaries 的 get / list")
    @SuppressWarnings("unchecked")
    void publicRoleTemplateRulesExactSnapshot() {
        Map<String, Object> publicRole = roleByName.get("plugin-yuejian-role-public");
        assertNotNull(publicRole, "必须存在名为 plugin-yuejian-role-public 的角色模板");

        Map<String, Object> metadata = (Map<String, Object>) publicRole.get("metadata");
        assertNotNull(metadata, "public 模板必须包含 metadata");
        Map<String, Object> labels = (Map<String, Object>) metadata.get("labels");
        assertNotNull(labels, "public 模板必须包含 labels");
        assertEquals("true", String.valueOf(labels.get(LABEL_AGGREGATE_ANONYMOUS)));
        assertEquals("true", String.valueOf(labels.get(LABEL_AGGREGATE_AUTHENTICATED)));

        List<Map<String, Object>> rules = (List<Map<String, Object>>) publicRole.get("rules");
        assertNotNull(rules, "public 模板必须定义 rules");
        assertEquals(1, rules.size(), "public 模板 rules 应严格只包含 1 条规则声明");

        Map<String, Object> rule = rules.get(0);
        List<String> apiGroups = toStringList(rule.get("apiGroups"));
        List<String> resources = toStringList(rule.get("resources"));
        List<String> verbs = toStringList(rule.get("verbs"));

        assertEquals(List.of(PUBLIC_API_GROUP), apiGroups, "apiGroups 必须且仅为 " + PUBLIC_API_GROUP);
        assertEquals(List.of("books", "annotations", "summaries"), resources,
                "resources 必须且仅为 [books, annotations, summaries]");
        assertEquals(List.of("get", "list"), verbs, "verbs 必须且仅为 [get, list]");
    }

    @Test
    @DisplayName("owner 角色模板防回归：故意不带 aggregate 标签，且不包含私有 CR 组或 * 通配符")
    @SuppressWarnings("unchecked")
    void ownerRoleTemplateMustNotAggregateAndNotExposeCrGroup() {
        Map<String, Object> ownerRole = roleByName.get("plugin-yuejian-role-owner");
        assertNotNull(ownerRole, "必须存在名为 plugin-yuejian-role-owner 的角色模板");

        Map<String, Object> metadata = (Map<String, Object>) ownerRole.get("metadata");
        assertNotNull(metadata, "owner 模板必须包含 metadata");
        Map<String, Object> labels = (Map<String, Object>) metadata.get("labels");
        if (labels != null) {
            assertFalse(labels.containsKey(LABEL_AGGREGATE_ANONYMOUS),
                    "owner 模板严禁带有 aggregate-to-anonymous 标签");
            assertFalse(labels.containsKey(LABEL_AGGREGATE_AUTHENTICATED),
                    "owner 模板严禁带有 aggregate-to-authenticated 标签");
        }

        List<Map<String, Object>> rules = (List<Map<String, Object>>) ownerRole.get("rules");
        assertNotNull(rules, "owner 模板必须包含 rules");

        for (Map<String, Object> rule : rules) {
            List<String> apiGroups = toStringList(rule.get("apiGroups"));
            List<String> resources = toStringList(rule.get("resources"));

            assertFalse(
                    apiGroups.contains(PRIVATE_CR_GROUP),
                    "owner 模板不应直接赋予私有 CR 组 " + PRIVATE_CR_GROUP + "，Halo RBAC 由超管直接穿透");
            assertFalse(apiGroups.contains("*"), "owner 模板 apiGroups 不得包含 *");
            assertFalse(resources.contains("*"), "owner 模板 resources 不得包含 *");
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> toStringList(Object obj) {
        if (obj == null) {
            return Collections.emptyList();
        }
        if (obj instanceof List<?> list) {
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                result.add(String.valueOf(item));
            }
            return result;
        }
        return List.of(String.valueOf(obj));
    }
}
