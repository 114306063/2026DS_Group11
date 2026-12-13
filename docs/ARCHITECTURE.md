# 系統架構與模組

## 現況（讀取 main）
- Maven root：`HW8_Group11/moogle/`；`pom.xml` 宣告 Java 17、Spring Boot 4.1.2。此處僅記錄實際檔案設定，不代表已驗證該版本能下載或 build。
- `controller/SearchController.java`：`GET /api/search?q=...` 回傳 `Map<String,String>`。
- `service/TavilySearchService.java`：REST 查詢 Tavily，最多 10 筆，以標題作 key，因此同名網頁可能被覆蓋；API 失敗目前等同空結果。
- `src/main/resources/static/index.html`：原生 HTML/CSS/JS，`Object.entries(data)` 顯示結果。現有紫底、粉/黃配色保留。
- repository 根目錄 `data/music_keywords.csv` 已存在，header 為 `keyword,category,weight`。尚未看到 PageRanker、SiteRanker、Ranker 或共用 DTO。

## 目標資料流

```mermaid
flowchart TD
    UI[搜尋頁 E] --> CT[SearchController E]
    CT --> R[Ranker E]
    R --> A[TavilySearchService A]
    R --> B[KeywordService B]
    B --> CSV[(music_keywords.csv)]
    R --> W[WebCrawler A]
    R --> C[PageRanker C]
    R --> D[SiteRanker D]
    D --> C
    R --> S[依 siteScore 排序 E]
    S --> CT --> UI
```

搜尋候選保留原始排名；同一 URL 去重（先到者保留），不同 URL 即使標題相同亦保留。B 產生本次查詢的字詞清單，A 抓取各候選根頁及有限子頁；C 計算單頁分數，D 遞迴聚合網站樹分數，E 收集分數、排序、轉成 JSON。爬蟲不負責評分，關鍵字模組不負責排序，UI 不知道 Tavily 金鑰。

## 檔案規劃
以下新增檔案為目標結構，並非宣稱已存在。Java package 都在 `com.example.moogle` 下。

```text
repository/
├── AGENTS.md
├── CONTRIBUTING.md
├── docs/
├── data/music_keywords.csv             # B，保留既有 canonical CSV
└── HW8_Group11/moogle/
    ├── pom.xml                        # E 協調
    ├── src/main/java/com/example/moogle/
    │   ├── MoogleApplication.java     # 既有
    │   ├── controller/SearchController.java  # E，既有
    │   ├── model/                     # E，新，共用 DTO
    │   └── service/
    │       ├── TavilySearchService.java # A，既有
    │       ├── WebCrawler.java        # A，新
    │       ├── KeywordService.java    # B，新
    │       ├── PageRanker.java        # C，新
    │       ├── SiteRanker.java        # D，新
    │       └── Ranker.java            # E，新
    ├── src/main/resources/
    │   ├── application.properties     # E 協調
    │   └── static/index.html          # E，既有
    └── src/test/java/com/example/moogle/ # 各自負責對應測試
```

CSV 路徑不可硬編碼個人 C:\\Users 或僅依賴 repository 工作目錄。Maven resources 在 build 時將 repo 根目錄的 `data/music_keywords.csv` 和 `data/music_sites.csv` 納入 classpath `data/`（Maven 專案相對路徑 `../../data`），同時保留 `src/main/resources`。`KeywordService` 和 `TagService` 分別以 UTF-8 從 classpath 讀取各自的來源 CSV。打包與 classpath 驗收方式見 [TESTING.md](TESTING.md)。
