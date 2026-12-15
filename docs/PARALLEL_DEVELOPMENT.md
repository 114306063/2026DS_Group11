# Moogle v1.2 平行開發

基準為 main `79d8829`。詳細方法、欄位、公式和預設值見 [介面契約](INTERFACE.md)，驗收見 [TESTING.md](TESTING.md)。各人同步契約 PR 後，在自己的 worktree 與工作分支開發。這一輪先讓模組具備可測的 v1.2 方法，v1.1 路徑維持到 E 接線驗收。

| 組員／分支 | 可立即做的工作與檔案 | 依賴與替身 | 完成條件 |
|---|---|---|---|
| A / feature/a-search-crawler | TavilySearchService、WebCrawler、PublicPageFetcher、Crawl*、爬蟲工作池及對應測試。實作單次 Tavily 請求、根頁優先、去重計次、partial、診斷與並行限制。 | 吃搜尋字串、SearchCandidate 及 deadline，測試直接傳入文字和候選，用假的 transport、DNS、executor、時鐘及 robots fixture。無需 B 或真實 Tavily。 | 測試單次上游呼叫、批次回傳順序、停止原因、根頁屏障與拒絕；既有 SSRF、robots 和 redirect 測試仍通過。 |
| B / feature/b-keywords | KeywordService、兩份根目錄 CSV 及其測試。完成 QueryPlan、詞組／拆詞／停用詞規則、CSV 網域與分類理由。 | 只用原始字串、共用 record 與測試 CSV。無需 A 接上 Tavily、C 實作評分。 | 擴展可重現且不重複、維持舊 getKeywords、覆蓋 CSV 校驗與中英分詞，每個新網域在 PR 說明分類理由。 |
| C / feature/c-page-ranking | PageRanker、SearchHistoryService 及其測試。完成正式頁相關度、摘要備援可用性與命中旗標，保留舊算法。 | 自組 WebPage、標題、摘要與 RankingKeywords，用固定純文字與符號計算向量。無需 A、B。 | 公式、邊界、正負分、零分原因、詞組位置不重複、摘要缺失與無關內容均有測試。 |
| D / feature/d-site-ranking | SiteRanker、TagService 及其測試。完成雙尺度 DFS 聚合、前序子頁、網域及新版完整度標籤。 | 將固定 PageRelevance 的 lambda 注入 scoreRankedTree，手建 WebNode，網站 CSV 先用測試資源。無需 C 實作和 B 擴充 CSV。 | 每節點評分一次、原始 DFS 基準不變、相關度加權平均與前序正確、子網域邊界及標籤條件通過。 |
| E / feature/e-integration | Ranker、Controller、協調用服務、設定、model、static 及共同測試。先做排序、快取、並行請求合併、AbortController、前端顯示及測試。 | 排序及合併測試使用測試裝配的 function、supplier、executor 和時鐘。前端讀 v1.2 JSON fixture。待各 owner 的方法落地後才在正式組裝引用，E 私有測試接點由 E 維護。 | 排序和所有候選退化均可重現；期限、共用工作、快取、歷史計次、兩版 API 和桌面端通過。使用真實模組驗收後另開啟新版。 |

## 共用檔案規則

- `model/**`、公開 API、`INTERFACE.md`、`ARCHITECTURE.md`、`TESTING.md`、共同 fixture、pom、application 設定及前端由 E 維護。要更動請先讓 E 與對應 owner 確認。其他人可在自己的測試檔內放特定用途的 fixture。
- 本 PR 只交付資料 record，方法簽章由各 owner 在自己的 service 新增。跨模組實作以純輸入及測試替身並行，有缺的正式接線留到後續 PR。禁止加入可被 Spring 誤註冊為正式服務的假實作，禁止用 fixture 透過正式網址交付結果。
- 每個 PR 附上基準 commit、實際測試指令和結果，明列未接入項目。改動程式的 PR 需在 Java 17 環境通過完整 Maven Wrapper 測試。A、B、C、D 各自確認所屬安全或資料條件，E 整合時再驗證完整流程。

## 合併與啟用順序

1. 本 Draft 由 E 確認公式、命名與遷移方案，交 A–D 審查。契約與共用模型先合併，版本基準一致。
2. A、B、C、D 可同時開發和送審，無需互等。各自保留 v1.1 方法與現行 Spring 接線。D 的 v1.2 函式簽章無須引用 C 的新方法，D 舊版依賴的 PageRanker 已在 main。各 PR 根據實際變更與 CI 狀態合併，E 不代為合併。
3. E 的純排序、請求協調、前端及固定 fixture 測試可同時開發。待 A–D 介面可用後，再合併帶有真實裝配的整合 PR，先用明確版本參數開 v1.2 驗收。首輪可逐步啟用並行與快取，兩者未接好時沿用順序抓取及不快取。
4. 比較 v1.1 與 v1.2 的固定驗證資料及真人搜尋，再由 E 協調首次開啟 v1.2 預設及首頁切換。舊路由與模式的移除另行討論。

## 定案前由全組確認

- B 的初始歧義詞與停用詞清單、C 的 70/30 和正規化常數、E 的摘要折扣與同分 WEB 優先。
- D 的新完整度標籤文案與保留正分子頁條件。A 的全服容量、佇列及事件取樣。E 的快取版本策略與首次預設切換驗收條件。
- 遇到未合併工作與此提案不一致，先比較相容方法或測試接點，再由相關 owner 與 E 調整契約。
