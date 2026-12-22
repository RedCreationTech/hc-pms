(ns com.ruoyi.frontend.pages.ai.markdown-parser
  "纯函数 GFM Markdown 解析器 (支持表格、围栏代码块、标题、列表、引用与行内样式, 零外部依赖)."
  (:require
    [clojure.string :as str]))


(def ^:private inline-pattern
  #"`([^`]+)`|\*\*([^*]+)\*\*|~~([^~]+)~~|\[([^\]]+)\]\(([^)\s]+)\)|\*([^\s*][^*]*?)\*")


(defn safe-href?
  "只允许 http/https 与站内相对路径, 拦截 javascript:/data: 链接."
  [href]
  (let [s (str/lower-case (str/trim (str href)))]
    (or (str/starts-with? s "http://")
        (str/starts-with? s "https://")
        (str/starts-with? s "/"))))


(defn- match->inline-node
  [m]
  (cond
    (nth m 1) [:code (nth m 1)]
    (nth m 2) [:strong (nth m 2)]
    (nth m 3) [:del (nth m 3)]
    (nth m 4) (if (safe-href? (nth m 5))
                [:link (nth m 4) (nth m 5)]
                [:text (nth m 0)])
    (nth m 6) [:em (nth m 6)]
    :else [:text (nth m 0)]))


(defn parse-inline
  "将单行文本解析为行内节点向量."
  [text]
  (let [s (str (or text ""))
        re (js/RegExp. (.-source inline-pattern) "g")]
    (loop [idx 0 acc []]
      (if-let [m (.exec re s)]
        (let [start (.-index m)
              end (+ start (count (aget m 0)))
              groups (mapv #(aget m %) (range (.-length m)))
              acc (if (> start idx) (conj acc [:text (subs s idx start)]) acc)]
          (recur end (conj acc (match->inline-node groups))))
        (if (< idx (count s))
          (conj acc [:text (subs s idx)])
          acc)))))


(defn- fence-open? [line] (re-matches #"^\s*```([A-Za-z0-9_+-]*)\s*$" line))
(defn- fence-close? [line] (boolean (re-matches #"^\s*```\s*$" line)))


(defn- split-table-row
  [line]
  (let [trimmed (-> (str/trim line)
                    (str/replace #"^\|" "")
                    (str/replace #"\|$" ""))]
    (mapv str/trim (str/split trimmed #"\|" -1))))


(defn- table-sep-line?
  [line]
  (and (str/includes? line "|")
       (let [cells (split-table-row line)]
         (and (seq cells) (every? #(boolean (re-matches #"^:?-{1,}:?$" (str/trim %))) cells)))))


(defn- cell-align
  [cell]
  (let [c (str/trim cell)
        l? (str/starts-with? c ":")
        r? (str/ends-with? c ":")]
    (cond (and l? r?) "center" r? "right" :else "left")))


(defn- table-start?
  [lines i]
  (let [l1 (nth lines i "")
        l2 (nth lines (inc i) "")]
    (and (str/includes? l1 "|")
         (< (inc i) (count lines))
         (table-sep-line? l2))))


(defn- heading-match [line] (re-matches #"^\s*(#{1,4})\s+(.+)$" line))
(defn- ul-match [line] (re-matches #"^\s*[-*+]\s+(.+)$" line))
(defn- ol-match [line] (re-matches #"^\s*\d+\.\s+(.+)$" line))
(defn- quote-match [line] (re-matches #"^\s*>\s?(.*)$" line))
(defn- hr-line? [line] (boolean (re-matches #"^\s*(?:---|\*\*\*|___)\s*$" line)))


(defn- take-code-block
  [lines i]
  (let [lang (second (fence-open? (nth lines i)))
        n (count lines)]
    (loop [j (inc i) buf []]
      (cond
        (>= j n) [{:type :code :lang lang :text (str/join "\n" buf)} j]
        (fence-close? (nth lines j)) [{:type :code :lang lang :text (str/join "\n" buf)} (inc j)]
        :else (recur (inc j) (conj buf (nth lines j)))))))


(defn- pad-row
  [cells width]
  (let [cnt (count cells)]
    (if (< cnt width)
      (into cells (repeat (- width cnt) ""))
      (subvec cells 0 width))))


(defn- take-table-block
  [lines i]
  (let [headers (split-table-row (nth lines i))
        aligns (mapv cell-align (split-table-row (nth lines (inc i))))
        width (count headers)
        n (count lines)]
    (loop [j (+ i 2) rows []]
      (let [line (when (< j n) (nth lines j))]
        (if (and line (not (str/blank? line)) (str/includes? line "|"))
          (recur (inc j) (conj rows (pad-row (split-table-row line) width)))
          [{:type :table :headers headers :aligns (pad-row aligns width) :rows rows} j])))))


(defn- take-matched-lines
  [lines i matcher block-type key-name]
  (let [n (count lines)]
    (loop [j i acc []]
      (if-let [m (and (< j n) (matcher (nth lines j)))]
        (recur (inc j) (conj acc (second m)))
        [{:type block-type key-name acc} j]))))


(defn- special-block-start?
  [lines i]
  (let [line (nth lines i)]
    (or (str/blank? line) (fence-open? line) (table-start? lines i)
        (heading-match line) (ul-match line) (ol-match line)
        (quote-match line) (hr-line? line))))


(defn- take-paragraph
  [lines i]
  (let [n (count lines)]
    (loop [j i acc []]
      (if (and (< j n) (or (= j i) (not (special-block-start? lines j))))
        (recur (inc j) (conj acc (nth lines j)))
        [{:type :paragraph :lines acc} j]))))


(defn- consume-block
  [lines i]
  (let [line (nth lines i)]
    (cond
      (fence-open? line) (take-code-block lines i)
      (table-start? lines i) (take-table-block lines i)
      (heading-match line) (let [[_ hashes title] (heading-match line)]
                             [{:type :heading :level (count hashes) :text (str/trim title)} (inc i)])
      (hr-line? line) [{:type :hr} (inc i)]
      (ul-match line) (take-matched-lines lines i ul-match :ul :items)
      (ol-match line) (take-matched-lines lines i ol-match :ol :items)
      (quote-match line) (take-matched-lines lines i quote-match :quote :lines)
      :else (take-paragraph lines i))))


(defn parse-blocks
  "将 Markdown 文本解析为块级 AST 向量."
  [md]
  (let [lines (str/split-lines (str/replace (str (or md "")) #"\r\n" "\n"))
        n (count lines)]
    (loop [i 0 acc []]
      (cond
        (>= i n) acc
        (str/blank? (nth lines i)) (recur (inc i) acc)
        :else (let [[blk next-i] (consume-block lines i)]
                (recur next-i (conj acc blk)))))))
