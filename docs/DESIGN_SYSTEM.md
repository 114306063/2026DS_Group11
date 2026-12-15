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

Unbounded（標題）與 Noto Sans TC（內文）；備援 Microsoft JhengHei / sans-serif。h1 使用現有 clamp(40px,9vw,64px)，結果標題 17px/700，輔助文字 13px；結果區外框 max-width 900px，搜尋與標題內容維持原有 680px 寬度（原 720px 容器扣除兩側留白），全頁水平 padding 20px，卡片圓角14px、搜尋框與按鈕 pill。保留 480px 以下搜尋列直排與 prefers-reduced-motion。

## 互動契約

- 初始：搜尋框、熱門 chips、標題；不顯示假結果。Enter、搜尋按鈕及 chip 都走同一 doSearch。
- 空輸入：不送請求，提示先輸入。載入：既有唱片旋轉及等化器，status 語意可讀；舊請求以 AbortController 或 request id 淘汰，避免較慢的舊結果覆蓋新結果。
- 成功：依 API 陣列順序顯示，卡片含排名（陣列索引+1）、標題、hostname、摘要（可空）、siteScore；頁面分數可放次要資訊。顯示分數不重新排序，不標成百分比。已評分的 partial 結果標示「部分資料未取得」。未評分卡片顯示「未評分」，不再重複顯示部分資料提示。網域與網站標籤以能換行的圓角小標籤呈現。
- 摘要：以純文字呈現，僅在畫面去除 Markdown 標題、表格分隔等格式符號，保留例如 `AC/DC`、`P!nk` 的有意義字元。桌面最多 3 行，480px 以下最多 2 行，超出省略。原始摘要與評分資料照舊。
- 相關子網頁：用虛線分隔，標題靠左、分數靠右；預設前三筆，其餘依原順序展開。空清單顯示「未取得子頁」。0 分照常顯示，只有子頁資料明確標示未命中時才顯示「未命中關鍵字」，不會從網站層級推斷。
- 無結果：明確提示更換字詞。HTTP 非2xx/格式錯誤：顯示可重試錯誤，不能與無結果混淆。完成或失敗後停止載入動畫，只更新最新請求。
- 網頁標題/摘要/URL 皆不可信；文字以 textContent 插入，不將外部內容放入 innerHTML。驗證連結為 http/https，再設 href；新分頁保留 rel=noopener noreferrer。保留鍵盤 focus、aria-live、可讀錯誤；顏色不是唯一狀態指示。

排名卡片以次要文字顯示「原排名 → 現排名」。原排名取 API 的 originalRank，現排名取陣列位置（從 1 起算）。

首頁沿用舊搜尋 Map，`/?ranked=1` 讀取排名陣列並依 API 順序呈現。明確開啟 `/?ranked=1&version=1.2` 時向同一排名 API 要求 v1.2，頁面仍可呈現 v1.1 回應。WEB 顯示正式網站總分和實際子頁分數，SUMMARY 標示「摘要備援」，ORIGINAL 標示「未評分」。共同排序分暫不顯示。標籤以 API 回傳文字顯示。fixture 供測試使用。
