# Moogle v1.2 期末驗收

2026-12-16，main 基準 `b7688b5`。真人查詢送往當時已運行、使用 #37 排名接線的本機服務。快取、請求合併、HTTP 測試與 JAR 另驗證 [PR #38](https://github.com/114306063/2026DS_Group11/pull/38) 的 `786fea5`。

## 改善與版本比較

v1.1 依原始網站分排序，無正式分的結果排後。v1.2 保留原始網站與子頁分供顯示，採網站樹正規化相關度及摘要備援分混排。v1.2 的顯式入口為 `/?ranked=1&version=1.2`，`/?ranked=1` 可比較 v1.1。

固定候選離線使用七組查詢、各八筆相同合成候選與同份文字，重跑 `RankingQualityTest`。平均 P@3 從 33.33% 到 80.95%，P@5 兩版均為 48.57%。例如 Bohemian Rhapsody 前五名原為導覽、堆詞、歌詞、歌曲、同名無關頁，新版為歌詞、歌曲、導覽、堆詞、同名無關頁。另在 SNSD 固定案例，舊版僅 Urban Dictionary 有正式 −11 分，Wikipedia 和 Fandom 無正式分，新版將兩者的摘要分 43.44 和 45.66 排到前方。網站樹同樣每頁 60 分時，原始站分可由 60 增為 105，正規化平均在兩種樹皆為 60。這些離線結果使用既有合成及固定輸入，真人樣本另列。

## 兩版真人比較

同一個查詢各版本皆向 Tavily 執行實際搜尋。各版候選可能因查詢擴展和上游回應變化而不同。周杰倫與 Bohemian Rhapsody Queen 的 v1.1 取自同日較早的測次，其餘取自本輪。重疊欄比較兩版各前五名的不同主機名稱。名次相關性先用標題與可見網址證據暫標，待第二位組員以實際候選內容複核。P@3、P@5 與 Hit@5 暫以未確認筆數不列為相關，分母為預定名額或有效查詢數。非音樂及無意義測例未納入優先九組的相關率。

意圖定義：Girls' Generation（韓國女團 SNSD 的介紹、歌曲或表演）、周杰倫（周杰倫的生平、作品或表演）、Bohemian Rhapsody Queen（Queen 的指定歌曲或可辨識的歌曲脈絡）、Abbey Road The Beatles 專輯（The Beatles 的指定專輯與曲目）、Queen（英國 Queen 樂團）、Apple（名為 Apple 的音樂作品或藝人）、Oasis（英國 Oasis 樂團）、五月天（台灣五月天樂團）、Lemon（曲名為 Lemon 的作品，The Lemon Song 不計）。

| 查詢 | v1.2 擴展計畫 | v1.1 正式筆數 | v1.2 WEB／SUMMARY／ORIGINAL | 秒數 v1.1 → v1.2 | 前五名主機重疊 |
|---|---|---:|---|---|---:|
| Girls' Generation | Girls' Generation SNSD music | 0 | 5/5/0 | 12.85 → 26.37 | 0 |
| 周杰倫 | 周杰倫 Jay Chou 歌曲 | 5 | 6/4/0 | 22.48 → 20.55 | 0 |
| Bohemian Rhapsody Queen | Bohemian Rhapsody Queen | 3 | 3/7/0 | 20.06 → 9.83 | 1 |
| Abbey Road The Beatles 專輯 | Abbey Road The Beatles 專輯 | 5 | 7/3/0 | 30.05 → 29.14 | 3 |
| Queen | Queen music band | 3 | 4/6/0 | 30.27 → 18.53 | 0 |
| Apple | Apple | 3 | 3/7/0 | 30.22 → 26.46 | 1 |
| Oasis | Oasis music band | 3 | 8/2/0 | 30.08 → 32.23 | 1 |
| 五月天 | 五月天 樂團 歌曲 | 3 | 4/6/0 | 20.77 → 22.06 | 0 |
| Lemon | Lemon song music | 5 | 5/5/0 | 30.18 → 32.00 | 0 |

| 版本 | 候選數 | 正式覆蓋 | 摘要覆蓋 | 排名分數覆蓋 | ORIGINAL | partial | P@3 暫定 | P@5 暫定 | Hit@5 暫定 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| v1.1 | 90 | 33.3% | — | 33.3% | — | 97.8% | 55.6% | 53.3% | 66.7% |
| v1.2 | 90 | 50.0% | 50.0% | 100.0% | 0.0% | 76.7% | 85.2% | 82.2% | 88.9% |

## v1.2 真人對抗查詢

下表為每筆首次送出的完整 HTTP 耗時。服務版本未啟用 #38 的快取，各筆耗時均不能作為命中時間。上游拒絕或沒有結果的覆蓋率填 N/A。

| 查詢 | HTTP | 候選 | WEB／SUMMARY／ORIGINAL | partial | 秒 | 排名分數覆蓋 |
|---|---:|---:|---|---:|---:|---:|
| Girls' Generation | 200 | 10 | 5/5/0 | 5 | 26.37 | 100.0% |
| 周杰倫 | 200 | 10 | 6/4/0 | 8 | 20.55 | 100.0% |
| Bohemian Rhapsody Queen | 200 | 10 | 3/7/0 | 9 | 9.83 | 100.0% |
| Abbey Road The Beatles 專輯 | 200 | 10 | 7/3/0 | 6 | 29.14 | 100.0% |
| Queen | 200 | 10 | 4/6/0 | 9 | 18.53 | 100.0% |
| Apple | 200 | 10 | 3/7/0 | 7 | 26.46 | 100.0% |
| Oasis | 200 | 10 | 8/2/0 | 9 | 32.23 | 100.0% |
| 五月天 | 200 | 10 | 4/6/0 | 8 | 22.06 | 100.0% |
| Lemon | 200 | 10 | 5/5/0 | 8 | 32.00 | 100.0% |
| Catfish and the Bottlemen | 200 | 10 | 6/4/0 | 9 | 33.89 | 100.0% |
| 草東沒有派對 | 200 | 10 | 8/2/0 | 8 | 33.64 | 100.0% |
| 周杰伦 | 200 | 10 | 3/4/3 | 10 | 24.01 | 70.0% |
| 宇多田ヒカル | 200 | 10 | 9/1/0 | 6 | 38.16 | 100.0% |
| 방탄소년단 | 200 | 10 | 4/3/3 | 10 | 32.28 | 70.0% |
| AC/DC | 200 | 10 | 5/5/0 | 8 | 34.66 | 100.0% |
| P!nk | 200 | 10 | 6/4/0 | 8 | 31.42 | 100.0% |
| !!! | 502 | — | — | — | 0.58 | N/A |
| 適合失戀的英文歌 | 200 | 10 | 3/0/7 | 8 | 8.40 | 30.0% |
| 周杰倫2000年代的情歌 | 200 | 10 | 5/0/5 | 6 | 20.51 | 50.0% |
| What is the best song by Queen | 200 | 10 | 4/6/0 | 6 | 25.59 | 100.0% |
| Tayler Swift | 200 | 10 | 2/8/0 | 9 | 14.62 | 100.0% |
| 台積電股價 | 200 | 10 | 7/2/1 | 9 | 31.71 | 90.0% |
| zzzxxyyy999 | 200 | 10 | 1/0/9 | 10 | 30.22 | 10.0% |

23 組均已送出，22 組回 HTTP 200，`!!!` 回 HTTP 502。220 筆候選中，正式評分 108 筆（49.1%），摘要備援 84 筆（38.2%），排行分數覆蓋 87.3%，ORIGINAL 28 筆（12.7%），partial 176 筆（80.0%）。`台積電股價` 的前五筆仍為股價或市場相關內容，另列為非音樂案例。無意義字串 `zzzxxyyy999` 回傳 10 筆 Tavily 候選，前五筆無明確相關性，僅一筆取得正式分，需複核「非空結果」對使用者的意義。`Tayler Swift` 前五名只有第五筆明確為 Taylor Swift，值得與 B、C 討論錯字及查詢命中規則。

### 前五名待複核

逐筆複核欄位及分母重算見 [九組雙版本人工複核清單](V12_RELEVANCE_REVIEW.md)。

`+` 為標題／網址可辨識相關，`-` 為偏離設定意圖，`?` 為資料不足。`待` 列出擴充測例的候選供複核。Facebook 個人貼文作者字樣已去除。此表未使用 rankScore 作標註。

| 查詢 | 版本 | 1 | 2 | 3 | 4 | 5 |
|---|---|---|---|---|---|---|
| Girls' Generation | 1.2 | + Snsd (So Nyeo Shi Dae) Girls Generation - Home（snsdsonyeoshidaegirlsgeneration.weebly.com） | + Girls' Generation 소녀시대 SNSD; Dreams Come True, KBS2 Music Bank - 27 FEB 2009 4K60 (Version 2.0)（www.youtube.com） | + Listen to Girls' Generation Songs（open.spotify.com） | + Girls' Generation: How SNSD Became K-Pop Icons（www.youtube.com） | + SNSD – GIRLS' GENERATION（snsdpix.wordpress.com） |
| 周杰倫 | 1.2 | + Facebook 貼文："周杰倫（英語：Jay Chou；1979年1月18日—），臺灣創作男歌手、鋼琴家、詞曲作家、唱片製片人。2000年周杰倫推出了首張專輯《杰倫》，他的音樂遍及亞太區和西方國家的台灣社群，是華語樂壇極具影…"（www.facebook.com） | + 周杰倫 - 維基百科，自由的百科全書（zh.wikipedia.org） | + EP.027 周杰倫 Jay Chou ：從古典指尖到華語樂壇聲音建築師，如何撬動時代的語法與文化想像？（www.youtube.com） | + ◎周杰倫 Jay Chou -- 最偉大的作品◎ ｜ www.wenxuecity.com（www.wenxuecity.com） | + 十一月的蕭邦 / 周杰倫 / Jay Chou（www.hitoradio.com） |
| Bohemian Rhapsody Queen | 1.2 | + Unraveling the Enigmatic Queen Bohemian Rhapsody Meaning（www.stayfreeradioip.com） | + Facebook 貼文：""Bohemian Rhapsody" is a song by the British rock band #Queen, released as the lead single from thei…"（www.facebook.com） | + Queen’s ‘Bohemian Rhapsody’: 14 Things About the Song on Its Birthday（www.billboard.com） | + Queen Bohemian Rhapsody 1975 Queen Songs（www.americanbio-tech.com） | + The two Queen songs that paved the way for Bohemian Rhapsody ｜ Louder（www.loudersound.com） |
| Abbey Road The Beatles 專輯 | 1.2 | + Abbey Road (Remastered 2009)專輯 - The Beatles 披頭四合唱團 - LINE MUSIC（music-tw.line.me） | + Abbey Road 艾比路 專輯深度解析與樂評 - The Beatles ｜ 弦外（artsubtext.com） | + 可能是世界上最著名的一条路——专辑推荐711.Abbey Road-The Beatles（Abbey Road）乐评（m.douban.com） | + Abbey Road:專輯介紹,專輯歌曲,商業表現,歌曲賞析,_中文百科全書（www.newton.com.tw） | + ‘Abbey Road’ - dấu ấn cuối cùng của huyền thoại The Beatles - Báo VnExpress Giải trí（vnexpress.net） |
| Queen | 1.2 | + BBC - Music - 7 Ages of Rock - Queen（www.bbc.co.uk） | + Queen Band ｜ Members, Discography & Music ｜ Study.com（study.com） | + Facebook 貼文："Queen is a British rock band formed in London in 1970, known for their eclectic musical style, theat…"（www.facebook.com） | + Queen Artist Profile ｜ AAE Music（www.aaemusic.com） | + Queen ｜ Proper Music Wiki ｜ Fandom（proper-music.fandom.com） |
| Apple | 1.2 | - Apple ｜ Library of Congress（www.loc.gov） | - Apple 蘋果 ｜ 中文介紹 中英字幕 ｜ English/Chinese（www.youtube.com） | - AAPL: Apple defined, key history, primary product lineup - 9to5Mac（9to5mac.com） | - Apple Inc. - Wikipedia（en.wikipedia.org） | - Apple Inc. - Wikipedia（en.wikipedia.org） |
| Oasis | 1.2 | + OASIS ROCK BAND UNITED KINGDOM（www.solarnavigator.net） | + Oasis (band)（dlab.epfl.ch） | + Oasis Uncovered: The Iconic Impact of the Gallagher Brothers（kentamplinvocalacademy.com） | + Oasis (band) ｜ FREEYORK（freeyork.org） | + Oasis (band)（simple.wikipedia.org） |
| 五月天 | 1.2 | + 五月天（m.douban.com） | + 五月天专辑（doc.quark.cn） | + 五月天-快懂百科（m.baike.com） | + 五月天15首经典歌曲盘点- 西安本地宝（xa.bendibao.com） | + 五月天一共出过几张专辑？一共多少首歌？具体的歌名？_百度知道（zhidao.baidu.com） |
| Lemon | 1.2 | + U2 - Lemon Lyrics ｜ Lyrics.com（www.lyrics.com） | - Led Zeppelin The Lemon Song ｜ TikTok（www.tiktok.com） | + u2songs ｜ U2 - "Lemon" Single ｜（www.u2songs.com） | - The Lemon Song (Original) - Lyrics and Music by Led Zeppelin arranged by KrissKoriss（www.smule.com） | - The Lemon Song (Bonham/Jones/Page/Plant) - 6:19 by Led Zeppelin（www.murashev.com） |
| Catfish and the Bottlemen | 1.2 | 待 Bio - Catfish and the Bottlemen（www.gigshack.co.uk） | 待 Catfish and the Bottlemen Vinyl Records & Albums ｜ Rough Trade ｜ Rough Trade（www.roughtrade.com） | 待 Catfish and the Bottlemen - Celebrity Headliner（celebrityheadliner.com） | 待 Catfish and the Bottlemen - Tour Dates, Song Releases, and More（consequence.net） | 待 Catfish and the Bottlemen - Wikiwand（www.wikiwand.com） |
| 草東沒有派對 | 1.2 | 待 草東沒有派對 ｜ 影音focus（focus.lib.ntu.edu.tw?q=zh-hant%2F%E6%BC%82%E6%B5%81%E4%B8%96%E4%BB%A3%EF%BC%9A%E8%87%BA%E7%81%A3%E7%8D%A8%E7%AB%8B%E9%9F%B3%E6%A8%82%E9%81%B8%E9%9B%86%2F%E8%8D%89%E6%9D%B1%E6%B2%92%E6%9C%89%E6%B4%BE%E5%B0%8D） | 待 草東沒有派對 ｜ 草東沒有派對 Wiki ｜ Fandom（no-party-for-cao-dong.fandom.com） | 待 Medium（medium.com） | 待 草東沒有派對：從陽明山草東街到兩座金曲最佳樂團的十二年 ｜ Taiwan.md（taiwan.md） | 待 草東沒有派對 - 維基百科，自由的百科全書（zh.wikipedia.org） |
| 周杰伦 | 1.2 | 待 周杰伦(Jay Chou)的吉他谱(六线谱,GTP谱,PDF谱,图片谱,和弦谱),第3页（www.jitashe.org） | 待 周杰伦（Jay Chou，周董） - 网易云音乐（y.music.163.com） | 待 Jay Chou 周杰伦 слушать и скачать музыку, треки, mp3 – LightAudio（lightaudio.ru） | 待 Jay Chou Discography: Vinyl, CDs, & More ｜ Discogs（www.discogs.com） | 待 ‎Jay Chou Essentials - 歌單 - Apple Music（music.apple.com） |
| 宇多田ヒカル | 1.2 | 待 宇多田ヒカル　Utada Hikaru / 100SongWriter.com（100songwriter.com） | 待 宇多田ヒカル (Hikaru Utada) Lyrics, Songs, and Albums ｜ Genius（genius.com） | 待 - 宇多田ヒカル - UNIVERSAL MUSIC JAPAN（www.universal-music.co.jp） | 待 utadahikaru（www.instagram.com） | 待 Game Music :: Utada Hikaru（www.squareenixmusic.com） |
| 방탄소년단 | 1.2 | 待 BTS (방탄소년단 ) 'Body To Body " Music Video Fanmade（www.youtube.com） | 待 방탄소년단+(BTS) listen online. Music Mail.Ru（my.mail.ru） | 待 BTS (방탄소년단) - Music Evolution ｜ 2010 - 2026（www.youtube.com） | 待 BTS (방탄소년단) Lyrics, Songs, and Albums ｜ Genius（genius.com） | 待 Dynamite - BTS (방탄소년단) : 네이버 블로그（m.blog.naver.com） |
| AC/DC | 1.2 | 待 AC/DC（en.wikipedia.org） | 待 AC/DC ｜ Band, Members, Songs, & Facts ｜ Britannica（www.britannica.com） | 待 AC/DC (Band)（www.rollingstone.com） | 待 AC/DC – AXS TV（axs.tv） | 待 AC/DC Facts for Kids（kids.kiddle.co） |
| P!nk | 1.2 | 待 P!nk - Biografie ｜ NPO 3FM（www.npo3fm.nl） | 待 P!nk - Excellent Music Wiki（excellentmusic.miraheze.org） | 待 P!nk – AXS TV（axs.tv） | 待 P!nk ｜ P!nk Wiki ｜ Fandom（pink.fandom.com） | 待 ARTIST / P!nk（elpee.jp） |
| 適合失戀的英文歌 | 1.2 | 待 失戀英語歌詞 _歌詞大全網（www.appleofmyeye.com.tw） | 待 曾红遍全球的英文歌《The Day You Went Away》，失恋的人不要听_哔哩哔哩_bilibili（www.bilibili.com） | 待 求好聽的英文歌曲！多多益善，急求好聽的英文歌曲（www.diklearn.com） | 待 💔 失戀歌單：10首陪你走出陰霾的情歌推薦（musesingingstudio.com） | 待 推荐六首好听的治愈系英文歌曲，每一首都如天籁，你最喜欢哪一首_an_曲子_爱情（www.sohu.com） |
| 周杰倫2000年代的情歌 | 1.2 | 待 每個人的青春都有一首周杰倫！盤點10大經典「周氏情歌」　勾起青（www.ttshow.tw） | 待 除了周氏情歌你還可以聽⋯盤點5首周杰倫「經典饒舌歌曲」！ ｜ 台灣達人秀TTshow ｜ LINE TODAY（today.line.me） | 待 周杰倫演唱會歌單推薦！《可愛女人》、《安靜》15首經典必聽，這些歌居然已經20年！｜PopDaily 波波黛莉（www.popdaily.com.tw） | 待 周杰倫大巨蛋今搶票！演唱會歌單預測 粉絲敲碗這10首必唱 ｜ 娛樂 ｜ NOWnews今日新聞（www.nownews.com） | 待 「從前從前，有個人愛妳很久。」回味周杰倫6首經典情歌，穿越回到那一年的青春歲月 ｜ 草根影響力新視野（grinews.com） |
| What is the best song by Queen | 1.2 | 待 Is “Bohemian Rhapsody” Queen’s Best Song?（lanateramae.com） | 待 Aside from Bohemian Rhapsody, which is the best song by the band Queen? - Quora（www.quora.com） | 待 Is 'Crazy Little Thing Called Love' the best Queen song? - Quora（www.quora.com） | 待 Top 5 Queen Songs Of All Time That Will Rock You All Over Again（studyfinds.org） | 待 9 Best Queen Songs Of All Time ｜ Revised 2026（rocksoffmag.com） |
| Tayler Swift | 1.2 | 待 個人檔案（隱去名稱）（linkedin.com） | 待 Buy Tayler Swift Flowers Online In India - Etsy India（www.etsy.com） | 待 14 Is Tayler Swift Sick jobs in United States（www.linkedin.com） | 待 Is Tayler Swift Pregnant ｜ TikTok（www.tiktok.com） | 待 Taylor Swift - Wikipedia（en.wikipedia.org） |
| 台積電股價 | 1.2 | 待 台積電股價「上看8000元」？吳嘉隆看好台股「上看13萬點」背後原因曝光 - 民視新聞網（www.ftvnews.com.tw） | 待 台積電股價、市值雙創高 上市半導體指數越過800點新里程碑（tw.stock.yahoo.com） | 待 台積電股價 ｜ 搜尋結果 ｜ 經濟日報（money.udn.com） | 待 外資買盤持續敲進 台積電股價、市值 雙創新高 ｜ 市場焦點 ｜ 證券 ｜ 經濟日報（money.udn.com） | 待 台積電股價 關鍵字 - 風傳媒（www.storm.mg） |
| zzzxxyyy999 | 1.2 | 待 zzz999 (zzz) · GitHub（github.com） | 待 http://www.vibrationdata.com/apache.wav（www.vibrationdata.com） | 待 https://theodora.com/teddy/newyork/1702_06xxxx.wav（theodora.com） | 待 zzzzxxxx是什么？字符结构与常见语境说明 - 凤凰网资讯（www.gdfengyun.com） | 待 zzzzxxxx是什么？字符结构、含义边界与使用语境 - 股票 - 同花顺财经（www.gdfengyun.com） |
| Girls' Generation | 1.1 | + Girls' Generation: K-Pop Icon Overview ｜ PDF（www.scribd.com） | + Girls' Generation: K-Pop's Iconic 8-Member Group ｜ PDF ｜ Pop Music ｜ Popular Music（www.scribd.com） | + Girls' Generation（South Korean girl group）_Baiduwiki（baike.baidu.com） | + Girls' Generation - AsianWiki（asianwiki.com） | + Girls' Generation（Groupe musical féminin sud-coréen）_Baidu Encyclopédie（baike.baidu.com） |
| Abbey Road The Beatles 專輯 | 1.1 | + Abbey Road:專輯介紹,專輯歌曲,商業表現,歌曲賞析,_中文百科全書（www.newton.com.tw） | + Abbey Road 艾比路 專輯深度解析與樂評 - The Beatles ｜ 弦外（artsubtext.com） | + 《披頭四》The Beatles - Abbey Road (1969)｜文藝沙龍_by Brian（vocus.cc） | + Abbey Road (Remastered 2009)專輯 - The Beatles 披頭四合唱團 - LINE MUSIC（music-tw.line.me） | + Abbey Road 艾比路 专辑深度解析与乐评 - The Beatles ｜ 弦外（artsubtext.com） |
| Queen | 1.1 | - Queen Explained for Kids（smallwhale.org） | ? Queen - Wikiquote（en.wikiquote.org） | - QUEEN Definition & Meaning ｜ Dictionary.com（www.dictionary.com） | - What defines a queen? - Quora（www.quora.com） | - How to Pronounce Queen（deepenglish.com） |
| Apple | 1.1 | - Apple — BrandPedia（brand.com） | - Apple ｜ Ithy（ithy.com） | ? Apple - compination gmbh（www.compination.ch） | - Apple 蘋果 ｜ 中文介紹 中英字幕 ｜ English/Chinese（www.youtube.com） | - What is Apple - Definition, history and evolution（www.arimetrics.com） |
| Oasis | 1.1 | + Oasis (band) - Wikipedia（en.wikipedia.org） | + Oasis Uncovered: The Iconic Impact of the Gallagher Brothers（kentamplinvocalacademy.com） | + ‎Oasis en Apple Music（music.apple.com） | ? What Lies in Oasis Meaning: What Does 'Oasis' Really Mean?（proximityofcare.com） | ? Oasis - Weezerpedia（www.weezerpedia.com） |
| 五月天 | 1.1 | + 五月天 - 首頁（whsh110203.weebly.com） | + 五月天（xiapi.quotsoft.net） | ? https://www.douyin.com/hashtag/1556971211933697（www.douyin.com） | + 五月天是什么？从乐队名称到音乐语境 - 凤凰网资讯（www.gdfengyun.com） | + 五月天是什么？从乐队名称到音乐语境-新闻频道-和讯网（www.gzsteelw.com） |
| Lemon | 1.1 | - Health Benefits of Lemon: Nutrition, Uses, and Risks（www.webmd.com） | - Lemon（en.wikipedia.org） | - Lemon - Wikipedia（en.wikipedia.org） | - Health Benefits of Lemon: Nutrition, Uses, and Risks（www.webmd.com） | - Lemon ｜ Encyclopedia.com（www.encyclopedia.com） |
| 周杰倫 | 1.1 | + 周杰倫 - 台灣流行音樂維基館（www.tpmw.org.tw） | - 第七次作業（zjzsh.github.io） | - KUGOU7（pc.service.kugou.com） | + 周杰倫｜Taiwan.md（taiwan.md） | ? 抖音主題頁（www.douyin.com） |
| Bohemian Rhapsody Queen | 1.1 | + Celebrating Queen’s Bohemian Rhapsody Turning Diamond（www.musicmusingsandsuch.com） | + Unraveling the Enigmatic Queen Bohemian Rhapsody Meaning（www.stayfreeradioip.com） | + Cómo Queen creó su mítica canción hace 50 años（www.bbc.com） | + Bohemian Rhapsody (song)（bohemian-rhapsody.fandom.com） | + Bohemian Rhapsody ｜ song by Mercury（www.britannica.com） |

## 快取、前端與交付驗收

- #38 的 `mvnw.cmd clean package` 在隔離暫存目錄完成，270／270 測試通過。核對 JAR 包含兩份 CSV、`application.properties` 與 `static/index.html`。最新 #38 的 [Java 17 CI #87](https://github.com/114306063/2026DS_Group11/actions/runs/49802106348) 通過。原 worktree 的 Edge 暫存設定檔仍被占用，該處第一次 clean 失敗，隔離副本成功重跑。
- HTTP 測試讓 3 筆 Queen 與 5 筆 Oasis 請求同時送出。以 JOIN 事件和上游替身確認各自只啟動一次，回應分開，歷史各計 3、5 次。另驗證依序命中、正常空結果快取、逾時重試、期限和容量旗標，以及舊 API 相容性。已有固定時鐘測試覆蓋 TTL 和版本隔離。觀察到的瀏覽器寫出錯誤不計歷史，伺服器可能直到寫出時才知道瀏覽器已斷線。
- 封裝 JAR 在 Tavily 停用模式成功回應三種首頁入口。空字串、全形空白及 201 個 Emoji 回 400。單個 Emoji、全形英文及 200 個 Emoji 通過輸入驗證，後續依停用狀態回 503。
- 無頭 Edge 回歸使用最新首頁檔案與固定回應。WEB／SUMMARY／ORIGINAL、分數與標籤、原排名／現排名介面、子頁展開、空結果、錯誤、快速回應載入狀態、連續搜尋取消、鍵盤焦點、不安全連結與純文字渲染已操作。尺寸為桌面、320px 和 480px 的瀏覽器模擬；截圖在本機隔離 build 目錄。尚無實體手機或真人快取 UI 驗收。
- 四個指定真人效能查詢的 #38 快取冷啟／命中配對、加速比及真人同時請求留待啟動含 #38 的服務後測量。執行測試的終端無可用 Tavily 金鑰，現有 JVM 則是 #37。命中應由 `ranked_cache_hit` 與上游呼叫事件確認，現有數字無法推算命中速度。
- 既有六站爬取獨立重現記錄在 #38 的 TESTING.md，包含根頁 403、子頁 404／410、robots 拒絕和回應過大。對抗式樣本只記錄各查詢的 partial，尚未逐站重抓。HTTP 端到端超過 30 秒的案例需用 #38 的工作耗時事件和分段歷程進一步確認。

## 待協作與首頁切換

- B 可重現 `Apple` 維持原字串且前五名偏向水果、公司或產品。`Lemon` 已擴展為 `Lemon song music`，但前三名仍混入不同曲名。請先確認目標歧義策略，再決定資料規則。
- A 與 E 可針對 `宇多田ヒカル`、`Oasis` 等超過 30 秒的端到端案例，分段量上游、批次爬取、評分及寫出。robots、大小和安全限制維持原設定。
- C 可複核自然語言查詢摘要命中與多語別名字形，例如 `適合失戀的英文歌` 的 WEB／SUMMARY／ORIGINAL 為 3／0／7。D 聚合未發現需修改的具體缺陷。
- 首頁切換應獨立審查。先完成 #38 真人冷啟／命中配對與標註複核，再用既有網址參數驗收所選版本。切換時只改首頁未帶參數的預設選擇，保留舊搜尋與 v1.1 顯式回退入口，驗收通過後再由 E 確認。現階段保留原預設。

## 首次搜尋效能診斷補記（2026-12-17）

以含 #44 的 `c462409` 為基準，七組固定查詢各三次確認 MISS。21 組前後的排名 JSON 指紋及階段 4 推薦詞標頭一致。爬取約 237 ms，正式頁面評分約 103 ms，階段 4 約 1.10 ms，三者皆為固定替身下的中位數。新增根頁／子頁、評分／聚合及階段 4 觀測點，保留原核心演算法。完整數字與重跑指令見 [首次搜尋分段診斷](TESTING.md#首次搜尋分段診斷2026-12-17)。

真人資料仍使用上面的歷史紀錄。現有服務未確認含最新二進位、執行環境無合法金鑰可啟動新 JVM，因此這輪沒有以真人比較首次搜尋，也未驗證 10～15 秒及超過 30 秒比例。
