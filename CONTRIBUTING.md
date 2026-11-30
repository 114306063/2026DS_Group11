# Moogle 共同開發規範 v1

本版依目前 main 的 Java/Spring Boot 專案制定，保留既有五人分工。新增的技術契約為共同開發基準提案；組員確認後執行，若課程要求不同，先共同修訂文件。

## 分工與檔案權責
Java 根 package：`com.example.moogle`，路徑見 [ARCHITECTURE](docs/ARCHITECTURE.md)。

| 組員 | 既定職責 | 主要開發區域 | 建議分支 |
|---|---|---|---|
| A | Search / Crawler | service/TavilySearchService.java、service/WebCrawler.java | feature/a-search-crawler |
| B | Keyword Database | service/KeywordService.java、data/music_keywords.csv | feature/b-keywords |
| C | Page Ranking | service/PageRanker.java | feature/c-page-ranking |
| D | Site Ranking | service/SiteRanker.java | feature/d-site-ranking |
| E | System Integration | model/、service/Ranker.java、controller/SearchController.java、static/、整合測試與共同規範 | feature/e-integration |

各自新增對應測試，其他人的程式勿直接修改。`pom.xml`、設定、共用模型、契約與前端皆由 E 協調；若需新增依賴先提出用途、版本與替代方案。E 先交付共用模型/介面骨架，A–D 由其分支同步後才實作，避免每人自建不相容的 model。

## Git 操作（在 repository 根目錄）
首次：`git clone https://github.com/114306063/2026DS_Group11.git`。

每項任務開始：

```bash
git status
git switch main
git pull --ff-only origin main
git switch -c feature/a-search-crawler
```

上例為 A；其他組員使用自己的 branch。已有分支用 `git switch <branch>`，不要再次建立。切換前先提交或安全暫存自己的工作。

完成一小段可測試功能：

```bash
git status
git diff
git add <本次修改的檔案>
git commit -m "feat: implement search candidate retrieval"
git push -u origin feature/a-search-crawler
```

同步 main：在自己分支執行 `git fetch origin`、`git merge origin/main`；解決衝突後重新測試再 push。不得為了消除衝突直接選擇全部 ours/theirs 或強制覆蓋。避免 `git add .` 誤提交機密或其他人的檔案。

PR 目標 main，填寫功能、變更檔案、介面影響、測試結果、已知問題；至少一位組員 review，跨模組由相關負責人及 E 確認。通過測試才能合併；E 協調合併順序。GitHub branch protection 由管理者視權限設定，本文件本身不會啟用保護。

## 程式與環境
- Java 17，使用 Maven Wrapper，Spring Boot 版本以原 pom 為準。IDE 自由，全部以同一套 wrapper 指令驗證。Java 類別 PascalCase、方法/變數 camelCase、常數 UPPER_SNAKE_CASE；UTF-8、Java 每層 4 空白、新 JS/CSS 每層 2 空白；不要全檔自動格式化既有檔案。
- Java service 以 constructor injection 優先，純評分方法不要直接存取網路或讀檔；使用 `List` 保留順序，禁止以標題作唯一鍵。每次搜尋的資料不得污染下一次查詢。
- 設定使用環境變數，禁止提交 Tavily key；現有 `tavily.apiKey`/`tavily.enabled` 由 E 協調改為 `${TAVILY_API_KEY:}` / `${TAVILY_ENABLED:false}`。測試不用真金鑰。
- 任何公開介面變更先修改 INTERFACE.md、更新 fixture，並告知依賴者；不得單方面換欄位或分數算法。

## 整合順序（不指定日期）
1. E 建立共用 DTO、介面骨架及 mock API；A–D 同步。各模組用假資料獨立測試。
2. A、B 分別提交可用搜尋/爬蟲與關鍵字讀取。C 完成 Page Ranking，使用固定字詞測試。D 使用 A 的樹及 C 的評分介面計算 Site Ranking。
3. E 整合 Ranker、新 API 與 UI；舊 `/api/search` 保留至新流程通過測試，避免舊頁面中斷。
4. E 協調端到端測試（含失敗、空結果、同名網頁與同分排序），最後才以實際 Tavily 測試。每個 PR 自測，不集中到最後一天。
