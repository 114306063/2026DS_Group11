# 系統架構與模組

## 現行 main 基準

基準 main `b7688b5` 已合併 v1.2 ranked API（#37）。`/` 使用舊搜尋，`/?ranked=1` 使用 v1.1，`/?ranked=1&version=1.2` 使用新版。Java 編譯目標為 17。歷史紀錄及後續驗收見 [測試文件](TESTING.md) 與 [v1.2 驗收報告](V12_ACCEPTANCE.md)。

## v1.2 資料流

下圖包含 #38 交付的期限、工作合併、快取和回應完成計次接線。

```mermaid
flowchart TD
    UI[前端 E] --> HTTP[Controller E]
    HTTP --> PLAN[查詢計畫與關鍵字 B]
    PLAN --> JOB[期限、同查詢合併與快取 E]
    JOB --> R[Ranker E]
    R --> T[Tavily A]
    R --> W[根頁優先批次爬取 A]
    R --> TREE[遞迴網站評分 D]
    R --> SUMMARY[備援頁分 C]
    R --> TAG[標籤 D]
    R --> SORT[共同排名 E]
    HTTP --> HISTORY[搜尋歷史 C]
    PLAN --> KW[(music_keywords.csv)]
    TAG --> SITES[(music_sites.csv)]
```

E 將驗證後的原始查詢交給 B，將計畫中的擴展字串交給 A。A 的 Tavily 和批次爬蟲共用 E 的期限。A 保留根頁優先與同網站 DFS 樹，並彙總是否曾因全局截止或容量而中斷，細分診斷只記在後端。E 將 C 的頁分函式傳給 D，每頁只呼叫一次。D 聚合原始及共同尺度的網站分數，並以 B 的網域 CSV 產生標籤。沒有正式頁分的候選由 C 為標題與摘要計分，E 決定是否採用備援分及最終順序。D 透過函式取得新版頁分，因此可用 lambda 完成獨立測試。

## 模組邊界

| 負責 | 檔案與責任 |
|---|---|
| A | service/ 的 TavilySearchService、WebCrawler、PublicPageFetcher、Crawl*、爬蟲執行池；上游與爬取安全。 |
| B | KeywordService、repo 根目錄兩份 CSV；查詢語意、關鍵字與網域資料。 |
| C | PageRanker、SearchHistoryService；單頁與摘要演算法、記憶體歷史。 |
| D | SiteRanker、TagService；純網站樹聚合、網域及完整度標籤。 |
| E | 共用 model、Ranker、Controller、快取與請求合併、pom、設定、靜態 UI、共同文件與整合驗收。 |

Maven 以專案相對路徑 `../../data` 將根目錄的 `data/music_keywords.csv` 和 `data/music_sites.csv` 納入 classpath `data/`，保留 `src/main/resources`。KeywordService 和 TagService 各自讀取自己的 UTF-8 CSV。A 的抓取限制與 C 的公式常數各由所屬模組集中管理。E 管理跨模組的設定與版本。詳見 [介面契約](INTERFACE.md) 及 [平行開發](PARALLEL_DEVELOPMENT.md)。

### v1.2 搜尋分段診斷

現有 HTTP 完成 Filter 使用不透明 requestId 計算端到端時間，從 Controller 備妥回應到 Filter 寫出回應的區間為 serializeAndWriteMs。Coordinator 的 HIT／MISS／JOIN 事件使用 requestId，工作使用既有 workId。Ranker 記錄 QueryPlan、Tavily、批次爬取。RankingV12 累計正式網站樹及摘要評分時間，其餘為排序與組裝。共用工作與各 HTTP 請求各有耗時。計時使用單調時鐘，日誌省略查詢和憑證。
