package io.gatta.core.agent.tool

import io.gatta.core.agent.model.AgentToolSchema
import org.json.JSONArray

internal object AgentSkillToolCatalog {
    fun appendTo(
        tools: JSONArray,
        githubDiscovery: Boolean = false,
        githubInstall: Boolean = false,
    ) {
        tools
            .put(
                AgentToolSchema.tool(
                    name = "skills_list",
                    description = "List installed skills with their id, name, description, and capabilities. Use when the user asks what skills are available or whether a certain type of skill is installed.",
                    properties = AgentToolSchema.props(
                        "query" to AgentToolSchema.str("Optional keyword to filter by skill id, name, or description."),
                        "limit" to AgentToolSchema.int("Max results to return, 1-200, default 50."),
                    ),
                ),
            )
            .put(
                AgentToolSchema.tool(
                    name = "skills_read",
                    description = "Read the full SKILL.md body of an installed skill by id, name, or path. Use when you know a skill might be relevant but its full body was not injected this turn.",
                    properties = AgentToolSchema.props(
                        "skillId" to AgentToolSchema.str("The skill's id, name, or SKILL.md path. Use skills_list first if unsure."),
                        "maxChars" to AgentToolSchema.int("Max characters of body to return, 512-64000, default 16000."),
                    ),
                    "skillId",
                ),
            )
            .put(
                AgentToolSchema.tool(
                    name = "skills_read_resource",
                    description = "Read a bounded UTF-8 text resource inside an enabled Skill, such as references/guide.md. The path must be relative to that Skill root; this tool never executes scripts or reads outside the Skill.",
                    properties = AgentToolSchema.props(
                        "skillId" to AgentToolSchema.str("Installed Skill id, name, or SKILL.md path.", maxLength = 500),
                        "relativePath" to AgentToolSchema.str("Safe path relative to the Skill root, for example references/guide.md.", maxLength = 1_000),
                        "maxChars" to AgentToolSchema.int("Maximum characters returned, default 16000.", min = 512, max = 64_000),
                    ),
                    "skillId",
                    "relativePath",
                ),
            )
        if (githubDiscovery) appendGitHubDiscoveryTools(tools)
        if (githubInstall) appendGitHubInstallTool(tools)
    }

    private fun appendGitHubDiscoveryTools(tools: JSONArray) {
        tools
            .put(
                AgentToolSchema.tool(
                    name = "skills_list_curated",
                    description = "List installable Skills from the public openai/skills curated catalog. This is read-only. Use the returned commitSha as ref for a subsequent installation so the inspected content cannot change.",
                ),
            )
            .put(
                AgentToolSchema.tool(
                    name = "skills_inspect_github",
                    description = "Inspect a public GitHub repository and list every directory containing SKILL.md. This never installs anything. Use the returned commitSha as ref for installation; if multiple candidates match, ask the user to choose exact paths.",
                    properties = AgentToolSchema.props(
                        "repository" to AgentToolSchema.str("Public owner/repository or https://github.com/... repository/tree/blob URL.", maxLength = 500),
                        "ref" to AgentToolSchema.str("Optional branch, tag, or commit. Omit to use the repository default branch.", maxLength = 200),
                        "path" to AgentToolSchema.str("Optional repository-relative directory used to narrow discovery.", maxLength = 1_000),
                    ),
                    "repository",
                ),
            )
    }

    private fun appendGitHubInstallTool(tools: JSONArray) {
        tools.put(
            AgentToolSchema.tool(
                name = "skills_install_from_github",
                description = "Install selected Skill directories from a public GitHub repository. Paths must come from skills_inspect_github. If one replaceable user Skill conflicts, retry that exact repository, commitSha, path, and id with replaceExisting=true; built-in Skills can never be overwritten. Installation does not run bundled scripts, and installed Skills become available next turn.",
                properties = AgentToolSchema.props(
                    "repository" to AgentToolSchema.str("Public owner/repository or https://github.com/... repository/tree/blob URL.", maxLength = 500),
                    "ref" to AgentToolSchema.str("Optional branch, tag, or commit. Omit to use the repository default branch.", maxLength = 200),
                    "paths" to AgentToolSchema.arr(
                        items = AgentToolSchema.str(maxLength = 1_000),
                        description = "One or more exact repository-relative Skill root paths returned by inspection.",
                        minItems = 1,
                        maxItems = 20,
                        uniqueItems = true,
                    ),
                    "replaceExisting" to AgentToolSchema.bool("Set true only when precisely replaying one replaceable SKILL_CONFLICT. paths must contain one item and ref must use the conflict's commitSha."),
                    "expectedReplacementId" to AgentToolSchema.str("Required when replaceExisting is true. Copy the exact id from the single prior SKILL_CONFLICT result; never infer it.", maxLength = 500),
                ),
                "repository",
                "paths",
            ),
        )
    }
}
