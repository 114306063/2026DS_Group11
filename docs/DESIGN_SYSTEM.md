# Moogle 前端設計與使用流程

以目前 `static/index.html` 為基礎，不改品牌、前端框架或主要互動。由 E 維護，其他組員不另外建立獨立風格頁面。

| CSS token | 現有值 | 用途 |
|---|---|---|
| --bg | #1a1238 | 深紫背景 |
| --panel | #261b52 | 結果卡/輸入框 |
| --line | #3b2d78 | 邊框 |
| --text | #f4efff | 主要文字 |
| --muted | #a99fd0 | 輔助文字 |
| --pink | #ff4f81 | 音樂圖示/hover |
| --amber | #ffc857 | 主要搜尋按鈕、focus |

Unbounded（標題）與 Noto Sans TC（內文）；備援 Microsoft JhengHei / sans-serif。h1 使用現有 clamp(40px,9vw,64px)，結果標題 17px/700，輔助文字 13px；容器 max-width 720px、水平 padding 20px，卡片圓角14px、搜尋框與按鈕 pill。保留 480px 以下搜尋列直排與 prefers-reduced-motion。

## 互動契約

- 初始：搜尋框、熱門 chips、標題；不顯示假結果。Enter、搜尋按鈕及 chip 都走同一 doSearch。
- 空輸入：不送請求，提示先輸入。載入：既有唱片旋轉及等化器，status 語意可讀；舊請求以 AbortController 或 request id 淘汰，避免較慢的舊結果覆蓋新結果。
- 成功：依 API 陣列順序顯示，卡片含排名（陣列索引+1）、標題、hostname、摘要（可空）、siteScore；頁面分數可放次要資訊。顯示分數不重新排序，不標成百分比。partial 結果顯示「部分資料未取得」且不隱藏。
- 無結果：明確提示更換字詞。HTTP 非2xx/格式錯誤：顯示可重試錯誤，不能與無結果混淆。完成或失敗後停止載入動畫，只更新最新請求。
- 網頁標題/摘要/URL 皆不可信；文字以 textContent 插入，不將外部內容放入 innerHTML。驗證連結為 http/https，再設 href；新分頁保留 rel=noopener noreferrer。保留鍵盤 focus、aria-live、可讀錯誤；顏色不是唯一狀態指示。

現有 UI 讀取 Map；E 完成 ranked API 後，將 `Object.entries(data)` 改為陣列驗證與逐項 render，保持舊 endpoint 直到切換完成。fixture 可先用來開發，不可當真實結果。
