# 飛龍石（Wyvern Stone）

關鍵詞：飛龍石, Wyvern Stone, dragon_stone, 不穩固石, Unstable Stone, 鉀釩鈾礦, Carnotite, 揮發粉塵, Volatile Dust, 龍息, dragon breath, garnished, Create: Garnished, 250mB

英文顯示名是 **§eWyvern Stone**，物品／方塊 ID 是 `garnished:dragon_stone`（Create: Garnished，不是 Create Dragons Plus 的龍息方塊本身）。

製作分兩步（模組配方已核對）：

1. **物品應用（create:item_application）**：對 `garnished:carnotite`（Carnotite，鉀釩鈾礦）使用 `garnished:volatile_dust`（Volatile Dust，揮發粉塵），得到 `garnished:unstable_stone`（Unstable Stone，不穩固石）。配方檔：`data/garnished/recipe/item_application/unstable_stone/base.json`。
2. **灌注（create:filling）**：把 250 mB 的龍息流體（標籤 `#c:dragon_breath`）灌注進不穩固石，得到飛龍石 `garnished:dragon_stone`。配方檔：`data/garnished/recipe/filling/wyvern_stone/base.json`。

各種磚、階梯、牆等變種也是先做成對應的不穩固石，再各灌注 250 mB 龍息。龍息流體可由 Create Dragons Plus 等模組提供。

來源：garnished 配方 JSON 與 en_us 名稱。
