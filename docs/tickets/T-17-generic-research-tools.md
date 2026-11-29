# T-17 通用查資料工具＋通用 skill（已拆分）

原本估 +400 行，超過每張 150～350 行的 review 量，拆成三張，依序做：
- [T-17a](./T-17a-file-tools.md) 讀檔工具：`list_mods`、`list_files`、`read_file`
- [T-17b](./T-17b-tag-lang-refs.md) `resolve_tag`、`lookup_lang`、`find_references`
- [T-17c](./T-17c-research-skill.md) 通用 skill `mine-chat-lm-research`＋物品程式碼索引＋prompt 一句

背景：實機問「鑽石菜刀能上哪些附魔」，AI 沒有能讀 jar 資料檔的工具，只好開終端機 grep、寫 Python。方向（使用者決定）：不要每種問題做一支專用工具，給通用的基礎工具，再用 skill 教 AI 怎麼查；AI 不能用終端機。
