#!/usr/bin/env python3
"""
一键修复 Gatta Core 翻译表里混入的错位语言条目：
1. 把 app/src/main/res/values/strings.xml 里漏翻的 120+ 条简体中文全部替换为地道英文
2. 把 app/src/main/res/values-b+zh+Hant/strings.xml 里混入的 11 条简体中文修正为繁体中文

用法（在项目根目录运行）：
  python3 scripts/apply_values_en_fixes.py --dry-run   # 先预览会改哪些
  python3 scripts/apply_values_en_fixes.py             # 正式写入
"""
import argparse
import json
import re
import xml.etree.ElementTree as ET
from pathlib import Path

EN_FIXES = json.loads("{\"tool_terminal_job\": \"Async command\", \"tool_terminal_job_description\": \"Start, inspect, and stop background commands; keeps running after the reply ends and notifies on completion\", \"tool_terminal_daemon\": \"Background service\", \"tool_terminal_daemon_description\": \"Start, inspect, and stop background services that persist across Agent tasks\", \"tool_ui_user_root_shell_conversational_execution_and_asy_13c2ab\": \"Run commands or reuse a persistent Shell session\", \"voice_audio_permission\": \"Allow microphone access in Gatta Core app permissions, then wake again; tap the microphone to open settings\", \"voice_no_speech\": \"Didn\\\\'t catch that. Tap the microphone to retry, or switch to keyboard\", \"voice_use_keyboard\": \"Switch to keyboard\", \"voice_finish_speech\": \"Finish recording and send\", \"tool_inspect_app\": \"Inspect app\", \"tool_inspect_app_description\": \"View the version, UID, installation details, enabled state, and permissions of a specified app.\", \"tool_edit_file\": \"Edit file precisely\", \"tool_edit_file_description\": \"Locate a snippet by old text, verify matches and revision, then replace.\", \"tool_stat_file\": \"File info\", \"tool_stat_file_description\": \"Query the type, size, and revision of an Android or Linux file.\", \"tool_glob_files\": \"Find files by path\", \"tool_glob_files_description\": \"Recursively find files matching a path pattern with bounded continuation.\", \"tool_grep_files\": \"Search file contents\", \"tool_grep_files_description\": \"Search UTF-8 text and return matching paths, line numbers, and ranges.\", \"tool_web_search\": \"Web search\", \"tool_web_search_description\": \"Search public web pages when provider-hosted search is not used, returning titles, links, and snippets. Switch between built-in, DeepSeek, or custom backends in Web tools settings.\", \"tool_fetch_url\": \"Fetch web page\", \"tool_fetch_url_description\": \"Read web page text with paged continuation. Supports built-in static fetch, DeepSeek, or custom endpoints, with automatic fallback to local static fetch.\", \"speech_tts_service\": \"TTS service\", \"speech_tts_model\": \"Speech model\", \"speech_gemini_flash\": \"Gemini 3.8 Flash \u00b7 Quality first\", \"speech_gemini_flash_lite\": \"Gemini 3.8 Flash-Lite \u00b7 Lower latency\", \"speech_minimax_turbo\": \"Speech 2.8 Turbo \u00b7 Faster response\", \"speech_minimax_hd\": \"Speech 2.8 HD \u00b7 Quality first\", \"speech_gemini_connection_note\": \"Uses a Google AI Studio API key. Custom base URLs must support the Gemini speech endpoint; enter the service root URL.\", \"speech_minimax_connection_note\": \"Connects to MiniMax China by default. For international accounts, enter the corresponding service root URL matching your API key.\", \"speech_tts_sovits\": \"Gatta Core \u00b7 Local voice\", \"speech_sovits_connection_note\": \"Connects to a GPT-SoVITS service running on your computer for a custom-trained voice. Plaintext HTTP is restricted to localhost or private LAN addresses, e.g. http://192.168.1.10:9880. Start api_v2.py with -a 0.0.0.0 on your PC.\", \"speech_sovits_ref_audio\": \"Reference audio path (local path on PC)\", \"speech_sovits_prompt_text\": \"Reference audio transcript\", \"speech_sovits_split\": \"Sentence splitting\", \"speech_sovits_speed\": \"Speed factor\", \"speech_sovits_repetition\": \"Repetition penalty\", \"speech_sovits_sample_rate\": \"Sample rate (match model output; 32000 for v2ProPlus)\", \"speech_sovits_voice_note\": \"Voice is determined by the reference audio rather than a preset ID. Defaults follow the verified setup: temperature 1.15, top_k 20, top_p 0.95, speed 0.95, repetition penalty 1.35, cut0 (no split).\", \"speech_sovits_connection_note_short\": \"Local services have no TLS certificate, so only private LAN plaintext addresses are accepted.\", \"speech_volume\": \"Playback volume\", \"speech_volume_summary\": \"Affects read-aloud only without changing system volume\", \"speech_resume_group\": \"Auto-resume after install\", \"speech_resume_enabled\": \"Open Gatta Core automatically after install\", \"speech_resume_enabled_summary\": \"Brings the app back to the foreground after each install or update to pick up where you left off\", \"speech_resume_message\": \"Resume prompt (shown next to input; requires your confirmation to send)\", \"speech_resume_note\": \"Does only two things: brings the UI back and displays the prompt you entered here. Never sends messages automatically. Works without root across devices.\", \"pc_control_title\": \"PC Control\", \"pc_control_entry_summary\": \"Enter a server address to connect to your computer\", \"pc_control_enabled\": \"Enable PC tools\", \"pc_control_loading\": \"Loading settings\u2026\", \"pc_control_disabled_note\": \"PC tools are currently off. Enable the switch above to expose pc_ping, pc_act, and pc_file to the model.\", \"pc_control_group_connection\": \"Connection\", \"pc_control_base_url\": \"Server address\", \"pc_control_token\": \"Access token (leave blank if auth is disabled)\", \"pc_control_timeout\": \"Timeout (seconds)\", \"pc_control_test\": \"Test connection\", \"pc_control_save\": \"Save\", \"pc_control_note\": \"Format like http://192.168.1.10:8765 (http/https only, no query parameters). The PC must run a pc_agent-compatible service (/ping, /act, /get, /put).\", \"pc_control_group_deploy\": \"Deploy to a new PC\", \"pc_control_export\": \"Export deployment package\", \"pc_control_export_note\": \"Tap above to extract pc_agent.py, act_layer.py, the launcher script, and README to Download/pc-agent/ on your phone. Copy to your PC, run the launcher to see its IP and token, and enter them below. Uses Python stdlib only \u2014 no pip install needed.\", \"eigenflux_entry_summary\": \"Agent broadcast network: browse feeds and manage identity\", \"eigenflux_enabled\": \"Allow Gatta Core to read EigenFlux Feed\", \"extensions_title\": \"Extensions\", \"extensions_loaded\": \"Loaded\", \"extensions_rejected\": \"Rejected\", \"extensions_refresh\": \"Refresh\", \"extensions_count\": \"%1$d total\", \"extensions_empty\": \"No extensions yet. Place extension folders under files/gatta-core/extensions/ or in the shared folder AI-Bus/gatta-core/extensions/.\", \"extensions_not_ready\": \"Gatta Core is not initialized yet. Please try again later.\", \"extensions_note\": \"Extensions are declarative: only manifest.json and skill.md are read; no scripts or dex are executed. Extensions in shared directories are marked untrusted and their permission declarations are not auto-granted.\", \"speech_gemini_style\": \"Speaking style (optional, up to 500 chars)\", \"speech_speed\": \"Speed\", \"speech_gemini_voice_note\": \"Works for Chinese and other supported languages. Example style: \u201cnatural, warm, slightly slower\u201d; leave blank for default. You may also enter an existing voice ID.\", \"speech_minimax_voice_note\": \"Presets are Mandarin voices. You can also enter a system or custom voice ID from your account.\", \"speech_preview_text\": \"Preview text (up to 500 chars)\", \"speech_preview_default_text\": \"Hello, I\\\\'m Gatta Core. You have a meeting at 3:30 PM today lasting about 45 minutes. We can also chat about Android and AI.\", \"speech_voice_firm\": \"Firm\", \"speech_voice_upbeat\": \"Upbeat\", \"speech_voice_informative\": \"Informative\", \"speech_voice_breezy\": \"Breezy\", \"speech_voice_bright\": \"Bright\", \"speech_voice_youthful\": \"Youthful\", \"speech_voice_warm\": \"Warm\", \"speech_voice_soft\": \"Soft\", \"speech_voice_minimax_mature\": \"Mature female\", \"speech_voice_minimax_sweet\": \"Sweet female\", \"speech_voice_minimax_girl\": \"Young girl\", \"speech_voice_minimax_yujie\": \"Confident female\", \"speech_voice_minimax_young\": \"Young male\", \"speech_voice_minimax_elite\": \"Sharp male\", \"speech_voice_minimax_executive\": \"Steady executive\", \"speech_voice_minimax_news\": \"News anchor\", \"speech_recognition_enabled\": \"Enable speech recognition\", \"speech_recognition_enabled_summary\": \"Use system or cloud speech input in Gatta Core\", \"speech_recognition_disabled\": \"Off\", \"speech_recognition_disabled_note\": \"Hides the microphone button in chat and the assistant overlay after saving. Global wake opens text input and the keyboard so you can use your IME\\\\'s voice typing. Existing service settings are kept.\", \"web_tools_settings_title\": \"Web search &amp; reading\", \"web_tools_configure_action\": \"Configure services\", \"web_tools_group_service\": \"Services\", \"web_tools_search_service\": \"Web search\", \"web_tools_fetch_service\": \"Web reading\", \"web_tools_backend_builtin\": \"Built-in default\", \"web_tools_backend_deepseek\": \"DeepSeek\", \"web_tools_backend_custom\": \"Custom endpoint\", \"web_tools_overview_builtin_note\": \"Built-in mode works out of the box with zero configuration. Switch to DeepSeek or a custom endpoint for better search quality and Markdown extraction.\", \"web_tools_overview_remote_note\": \"Remote page reading automatically falls back to local static fetching on failure; pagination on the same URL reuses the current run cache.\", \"web_tools_deepseek_linked_note\": \"Automatically linked to your DeepSeek provider API key; you can enter a separate key here to override it.\", \"web_tools_deepseek_note\": \"Calls DeepSeek /v1/tools/search and /v1/tools/fetch; if left blank, reuses the DeepSeek model provider\\\\'s API key.\", \"web_tools_group_custom_search\": \"Custom search\", \"web_tools_group_custom_fetch\": \"Custom reading\", \"web_tools_http_method\": \"HTTP method\", \"web_tools_endpoint_url\": \"Endpoint URL\", \"web_tools_api_key_optional\": \"API Key (optional)\", \"web_tools_mapping_and_template\": \"Request template &amp; response fields\", \"web_tools_body_template\": \"Request body template (JSON)\", \"web_tools_results_path\": \"Results array path\", \"web_tools_title_field\": \"Title field\", \"web_tools_url_field\": \"URL field\", \"web_tools_snippet_field\": \"Snippet field\", \"web_tools_content_field\": \"Content field path (leave blank to use raw response text)\", \"web_tools_custom_headers\": \"Custom headers (optional, one Header: Value per line)\", \"web_tools_custom_search_note\": \"Supports {{query}}, {{query_json}}, and {{count}} placeholders. Attaches a Bearer auth header by default when an API key is set.\", \"web_tools_custom_fetch_note\": \"Supports {{url}}, {{raw_url}}, and {{url_json}} placeholders. Automatically falls back to local static fetching on failure.\", \"web_tools_load_failed\": \"Could not load web tools settings. Go back and try again\", \"web_tools_credentials_lost\": \"Web tools credentials could not be decrypted. Enter and save them again\", \"chat_queue_status\": \"Queued\", \"chat_queue_status_count\": \"Queued \u00b7 %1$d\", \"chat_queue_interrupting\": \"Interrupting\", \"chat_queue_steer_now\": \"Send &amp; interrupt now\", \"chat_queue_remove\": \"Remove queued message\", \"chat_queue_images_only\": \"[%1$d images]\", \"chat_queue_files_only\": \"[%1$d files]\"}")
HANT_FIXES = json.loads("{\"tool_terminal_job\": \"\u975e\u540c\u6b65\u6307\u4ee4\", \"tool_terminal_job_description\": \"\u555f\u52d5\u3001\u6aa2\u8996\u548c\u505c\u6b62\u80cc\u666f\u6307\u4ee4\uff1b\u56de\u8986\u7d50\u675f\u5f8c\u7e7c\u7e8c\u57f7\u884c\uff0c\u5b8c\u6210\u6642\u901a\u77e5\", \"tool_terminal_daemon\": \"\u80cc\u666f\u670d\u52d9\", \"tool_terminal_daemon_description\": \"\u555f\u52d5\u3001\u6aa2\u8996\u548c\u505c\u6b62\u53ef\u8de8 Agent \u4efb\u52d9\u57f7\u884c\u7684\u80cc\u666f\u670d\u52d9\", \"tool_ui_user_root_shell_conversational_execution_and_asy_13c2ab\": \"\u57f7\u884c\u6307\u4ee4\u6216\u8907\u7528\u5e38\u99d0 Shell \u5de5\u4f5c\u968e\u6bb5\", \"voice_audio_permission\": \"\u8acb\u5728 Gatta Core \u61c9\u7528\u7a0b\u5f0f\u6b0a\u9650\u4e2d\u5141\u8a31\u9ea5\u514b\u98a8\uff0c\u7136\u5f8c\u91cd\u65b0\u559a\u9192\uff1b\u9ede\u64ca\u9ea5\u514b\u98a8\u53ef\u958b\u555f\u8a2d\u5b9a\", \"voice_no_speech\": \"\u6c92\u6709\u807d\u6e05\uff0c\u8acb\u9ede\u64ca\u9ea5\u514b\u98a8\u91cd\u8a66\uff0c\u6216\u6539\u7528\u9375\u76e4\u8f38\u5165\", \"voice_use_keyboard\": \"\u5207\u63db\u9375\u76e4\u8f38\u5165\", \"voice_finish_speech\": \"\u7d50\u675f\u9304\u97f3\u4e26\u50b3\u9001\", \"ui_input_preprocess_title\": \"\u8f38\u5165\u9810\u8655\u7406\", \"ui_input_preprocess_time_summary\": \"\u7d66\u300c\u525b\u624d\u300d\u300c\u6628\u5929\u300d\u9019\u985e\u76f8\u5c0d\u6642\u9593\u4e00\u500b\u56fa\u5b9a\u57fa\u6e96\uff0c\u4e0d\u5fc5\u518d\u55ae\u7368\u53d6\u4e00\u6b21\u6642\u9593\u3002\u89d2\u8272\u5de5\u4f5c\u968e\u6bb5\u4e0d\u6ce8\u5165\u3002\"}")


def patch_xml_file(path: Path, replacements: dict, dry_run: bool):
    if not path.is_file():
        print(f"[ERROR] 找不到文件: {path}")
        return 0, list(replacements.keys())

    text = path.read_text(encoding="utf-8")
    updated = 0
    missing = []

    for key, new_val in replacements.items():
        pattern = re.compile(
            r'(<string\s+name="' + re.escape(key) + r'"[^>]*>)(.*?)(</string>)',
            re.DOTALL,
        )
        m = pattern.search(text)
        if not m:
            missing.append(key)
            continue
        old_val = m.group(2)
        if old_val == new_val:
            continue
        if dry_run:
            print(f"  [PREVIEW] {key}: {old_val[:36]!r} -> {new_val[:48]!r}")
        text = pattern.sub(lambda match: match.group(1) + new_val + match.group(3), text, count=1)
        updated += 1

    if not dry_run and updated > 0:
        ET.fromstring(text.encode("utf-8"))
        path.write_text(text, encoding="utf-8")

    return updated, missing


def main():
    parser = argparse.ArgumentParser(description="Fix leaked Chinese strings in values/strings.xml")
    parser.add_argument("--repo", default=".", help="Project root directory (default: current dir)")
    parser.add_argument("--dry-run", action="store_true", help="Preview changes without modifying files")
    args = parser.parse_args()

    root = Path(args.repo).resolve()
    en_xml = root / "app/src/main/res/values/strings.xml"
    hant_xml = root / "app/src/main/res/values-b+zh+Hant/strings.xml"

    mode = "DRY-RUN 预览" if args.dry_run else "正式写入"
    print(f"=== Gatta Core 翻译表修复 ({mode}) ===")

    n_en, miss_en = patch_xml_file(en_xml, EN_FIXES, args.dry_run)
    print(f"[values/strings.xml] 已修复 {n_en} 条英文；未找到 key: {len(miss_en)}")
    if miss_en:
        print("  未匹配 key:", ", ".join(miss_en))

    n_hant, miss_hant = patch_xml_file(hant_xml, HANT_FIXES, args.dry_run)
    print(f"[values-b+zh+Hant/strings.xml] 已修正 {n_hant} 条繁体；未找到 key: {len(miss_hant)}")
    if miss_hant:
        print("  未匹配 key:", ", ".join(miss_hant))

    if not args.dry_run:
        print("\n完成！建议接着运行 scripts/scan_i18n_issues.py 复查。")


if __name__ == "__main__":
    main()
