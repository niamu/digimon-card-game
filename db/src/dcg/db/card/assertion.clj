(ns dcg.db.card.assertion
  (:require
   [clojure.data :as data]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.set :as set]
   [clojure.string :as string])
  (:import
   [java.io PushbackReader]))

(defn- rules
  "Card rules that differ across languages"
  [cards]
  (->> cards
       (filter :card/rules)
       (group-by :card/number)
       (reduce-kv (fn [accl number card-group]
                    (let [result
                          (->> card-group
                               (map (comp #(apply hash-map %)
                                          (juxt :card/id
                                                (comp frequencies
                                                      #(map :rule/type %)
                                                      :card/rules))))
                               (apply merge)
                               (into (sorted-map)))]
                      (if (apply = (vals result))
                        accl
                        (assoc accl number result))))
                  (sorted-map))))

(defn- dual-cards
  "DUAL Cards that differ across languages"
  [cards]
  (->> cards
       (filter :card/dual)
       (group-by :card/number)
       (reduce-kv (fn [accl number card-group]
                    (let [result
                          (->> card-group
                               (map (comp #(apply hash-map %)
                                          (juxt :card/id
                                                (comp #(select-keys % [:card/category
                                                                       :card/color
                                                                       :card/use-cost])
                                                      :card/dual))))
                               (apply merge)
                               (into (sorted-map)))]
                      (if (apply = (vals result))
                        accl
                        (assoc accl number result))))
                  (sorted-map))))

(defn- field-translations
  [field cards]
  (let [tr-map (->> cards
                    (sort-by (juxt (comp identity
                                         count
                                         :card/number)
                                   :card/parallel-id))
                    (reduce (fn [accl {:card/keys [number language]
                                      :as card}]
                              (assoc-in accl
                                        [number language]
                                        (get card field)))
                            (sorted-map))
                    (reduce-kv
                     (fn [accl _ m]
                       (->> (keys (dissoc m "ja"))
                            (map (fn [l]
                                   (let [text (get m l)]
                                     (when-not (get-in accl [l text])
                                       {l {text (get m "ja")}}))))
                            (apply merge-with merge accl
                                   {"ja" {(get m "ja") (get m "ja")}})))
                     {}))]
    (->> cards
         (reduce (fn [accl {:card/keys [id number language] :as card}]
                   (let [value (get card field)
                         ja-text (get-in tr-map [language value])]
                     (update accl number merge
                             {[id value] ja-text})))
                 {})
         (reduce-kv (fn [m number v]
                      (cond-> m
                        (not (apply = (vals v)))
                        (assoc number
                               (let [most-common (->> (vals v)
                                                      frequencies
                                                      (sort-by val >)
                                                      ffirst)]
                                 {:expected (reduce-kv (fn [accl l m]
                                                         (assoc accl l
                                                                (get (set/map-invert m)
                                                                     most-common)))
                                                       {}
                                                       tr-map)
                                  :errors (->> v
                                               (remove (fn [[_ ja]]
                                                         (= ja most-common)))
                                               (into {}))}))))
                    (sorted-map)))))

(defn- mentions
  [cards]
  (let [checked-card-numbers
        #{"P-067"
          "ST9-06"
          "BT1-017"
          "BT1-043"
          "BT2-012"
          "BT4-013"
          "BT5-012"
          "BT5-022"
          "BT6-029"
          "BT7-049"
          "BT7-052"
          "BT8-011"
          "BT8-036"
          "BT8-044"
          "BT8-112"
          "BT9-061"
          "EX1-003"
          "EX1-020"
          "EX3-040"
          "EX3-059"
          "EX3-060"
          "EX7-046"
          "BT11-011"
          "BT11-052"
          "BT11-054"
          "BT11-055"
          "BT11-059"
          "BT14-011"
          "BT14-016"
          "BT14-029"
          "BT14-054"
          "BT14-067"
          "BT15-016"
          "BT21-015"}]
    (->> cards
         (filter :card/icons)
         (group-by :card/number)
         (remove (fn [[number cards]]
                   (or (contains? checked-card-numbers number)
                       (every? (fn [card]
                                 (->> card
                                      :card/icons
                                      (every? (comp (partial not= :mention)
                                                    :icon/type))))
                               cards)
                       (->> cards
                            (group-by :card/language)
                            (every? (fn [[language cards]]
                                      (->> cards
                                           (mapcat :card/icons)
                                           (some (comp (partial = :mention)
                                                       :icon/type)))))))))
         (map (fn [[number cards]]
                [number
                 (->> cards
                      (keep (comp (fn [icons]
                                    (->> icons
                                         (filter (comp (partial = :mention)
                                                       :icon/type))
                                         seq))
                                  :card/icons)))]))
         (sort-by (comp (juxt count
                              identity)
                        first)))))

(defn- icon-translations
  [cards]
  (let [filter-fn (fn [{htype :icon/type}]
                    ;; TODO: Add support for all icon types
                    (or (= htype :timing)
                        (= htype :precondition)))
        fallback-tr-map {[:precondition "Once Per Turn"] [:precondition "ターン1回"]
                         [:precondition "每回合1次"] [:precondition "ターン1回"]
                         [:precondition "턴에 1회"] [:precondition "ターン1回"]
                         [:precondition "턴 1회"] [:precondition "ターン1回"]
                         [:timing "App Fusion"] [:timing "アプ合体"]
                         [:timing "应用合体"] [:timing "アプ合体"]
                         [:timing "어플 합체"] [:timing "アプ合体"]
                         [:precondition "Hand"] [:precondition "手札"]
                         [:precondition "手牌"] [:precondition "手札"]
                         [:precondition "패"] [:precondition "手札"]}
        tr-map
        (->> cards
             (sort-by (juxt (comp identity
                                  count
                                  :card/number)
                            :card/parallel-id))
             (reduce (fn [accl {:card/keys [number language icons]}]
                       (assoc-in accl
                                 [number language]
                                 (->> icons
                                      (filter filter-fn)
                                      (sort-by (juxt :icon/field
                                                     :icon/index))
                                      (map (juxt :icon/type
                                                 (comp (fn [s]
                                                         (subs s 1 (dec (count s))))
                                                       :icon/text))))))
                     (sorted-map))
             (reduce-kv
              (fn [accl _ m]
                (->> (keys (dissoc m "ja"))
                     (map (fn [l]
                            (let [new-texts (remove (fn [text] (get accl text))
                                                    (get m l))]
                              (->> (interleave
                                    new-texts
                                    (or (->> (get m "ja")
                                             ;; The fallback texts are known,
                                             ;; so pairing one by position
                                             ;; would only mistranslate
                                             (remove (fn [text]
                                                       (or (get (set/map-invert accl)
                                                                text)
                                                           (contains? (set (vals fallback-tr-map))
                                                                      text))))
                                             seq)
                                        (->> (keep-indexed
                                              (fn [idx text]
                                                (when (contains? (set new-texts)
                                                                 text)
                                                  idx))
                                              (get m l))
                                             (map #(nth (get m "ja") % nil)))))
                                   (apply hash-map)))))
                     (apply merge accl)))
              {}))]
    (-> (group-by :card/number cards)
        (update-vals (fn [cards]
                       (let [l-map
                             (reduce
                              (fn [accl {:card/keys [language icons]}]
                                (update accl
                                        language
                                        (fnil (comp set concat) [])
                                        (->> icons
                                             (filter filter-fn)
                                             (map (juxt :icon/type
                                                        (comp (fn [s]
                                                                (subs s 1 (dec (count s))))
                                                              :icon/text))))))
                              {}
                              cards)]
                         (reduce-kv (fn [m l texts]
                                      (let [result
                                            (remove
                                             (fn [text]
                                               (or (contains? (get l-map "ja")
                                                              (get tr-map text))
                                                   (contains? (get l-map "ja")
                                                              (get fallback-tr-map text))))
                                             texts)]
                                        (cond-> m
                                          (and (seq result)
                                               (get l-map "ja"))
                                          (assoc l result))))
                                    {}
                                    (dissoc l-map "ja")))))
        (as-> #__ xs
          (reduce-kv (fn [m number v]
                       (cond-> m
                         (seq v)
                         (assoc number v)))
                     (sorted-map)
                     xs)))))

(defn- digixros-icons
  "DigiXros icons should never be the first"
  [cards]
  (let [ignored-card-numbers #{"BT10-063"}]
    (->> cards
         (remove (fn [{:card/keys [number]}]
                   (contains? ignored-card-numbers
                              number)))
         (filter (fn [{:card/keys [icons]}]
                   (some (fn [{icon-type :icon/type
                               :icon/keys [index]}]
                           (and (= :digixros icon-type)
                                (zero? index)))
                         icons)))
         (map (juxt :card/language :card/number))
         set
         (sort-by second))))

(defn- icons
  "Card icons that differ across languages"
  [cards]
  (->> cards
       (group-by :card/number)
       (reduce-kv (fn [accl number card-group]
                    (let [result
                          (->> card-group
                               (map (comp #(apply hash-map %)
                                          (juxt :card/id
                                                (comp #(dissoc % :mention)
                                                      frequencies
                                                      #(map :icon/type %)
                                                      (fn [{:card/keys [icons]
                                                            {dual-icons :card/icons}
                                                            :card/dual}]
                                                        (concat icons
                                                                dual-icons))))))
                               (apply merge)
                               (into (sorted-map)))]
                      (if (apply = (vals result))
                        accl
                        (assoc accl number result))))
                  (sorted-map))))

(defn- text-fields
  "Card text fields that differ across languages"
  [cards]
  (->> cards
       (group-by :card/number)
       (reduce-kv (fn [accl number card-group]
                    (let [expected-keys
                          (->> card-group
                               (map (fn [card]
                                      (->> [:card/name
                                            :card/form
                                            :card/attribute
                                            :card/type
                                            :card/effect
                                            :card/inherited-effect
                                            :card/security-effect]
                                           (select-keys card)
                                           (reduce-kv
                                            (fn [m k v]
                                              (cond-> m
                                                (and (string? v)
                                                     (not (string/starts-with?
                                                           v "※")))
                                                (assoc k v)))
                                            {})
                                           keys)))
                               (sort-by count >)
                               first)
                          diffmap
                          (reduce (fn [accl2 {:card/keys [id] :as card}]
                                    (let [ks (-> card
                                                 (select-keys expected-keys)
                                                 keys)]
                                      (cond-> accl2
                                        (not= ks expected-keys)
                                        (assoc id
                                               (set/difference
                                                (set expected-keys)
                                                (set ks))))))
                                  {}
                                  card-group)]
                      (cond-> accl
                        (seq diffmap)
                        (assoc number diffmap))))
                  (sorted-map))))

(defn- card-values
  "JA card values that differ which are used as common values across languages"
  [cards]
  (->> cards
       (group-by :card/number)
       (reduce-kv
        (fn [accl number card-group]
          (let [result
                (->> card-group
                     (map (comp #(apply hash-map %)
                                (juxt :card/id
                                      #(->> [:card/category
                                             :card/color
                                             :card/rarity
                                             :card/level
                                             :card/dp
                                             :card/play-cost
                                             :card/use-cost
                                             :card/digivolution-requirements]
                                            (select-keys %)))))
                     (apply merge)
                     (into (sorted-map)))]
            (if (apply = (vals result))
              accl
              (assoc accl number result))))
        (sorted-map))
       (mapv (fn [[k v]]
               (let [issues (->> (partition 2 1
                                            (vals v))
                                 (map #(apply data/diff %))
                                 (remove (fn [[only-in-a only-in-b _in-both]]
                                           (and (nil? only-in-a)
                                                (nil? only-in-b))))
                                 (map #(take 2 %)))
                     issue-keys (vec (into #{} (mapcat (fn [x] (mapcat keys x)) issues)))
                     incorrect (->> (vals v)
                                    (map #(select-keys % issue-keys))
                                    frequencies
                                    (sort-by val)
                                    ffirst)
                     incorrect-fn (fn [[_ v]]
                                    (= (select-keys v issue-keys)
                                       incorrect))]
                 {k {:issue/keys issue-keys
                     :issue/incorrect (->> (filter incorrect-fn v)
                                           (map (fn [[k v]]
                                                  {k (select-keys v issue-keys)}))
                                           first)
                     :issue/correct (->> (remove incorrect-fn v)
                                         (map (fn [[_ v]]
                                                (select-keys v issue-keys)))
                                         first)}})))))

(defn- card-errata
  [cards]
  (->> cards
       (filter :card/errata)
       (remove (fn [{{:errata/keys [correction]} :card/errata :as card}]
                 (let [corrections (-> correction
                                       string/lower-case
                                       (string/replace "…" "")
                                       (string/replace "’" "'")
                                       (string/replace #"\]([A-Z])" "] $1")
                                       (string/replace #"(?i)\s*\[?((Inherited|Security)\s)?Effect\]?\s+"
                                                       "\n")
                                       string/trim
                                       string/split-lines
                                       (as-> #__ coll
                                         (map string/trim coll)))
                       s (->> [(:card/effect card)
                               (:card/inherited-effect card)
                               (:card/security-effect card)
                               (:card/form card)
                               (:card/attribute card)
                               (:card/type card)
                               (:card/name card)
                               (get-in card [:card/dual :card/effect])]
                              (remove nil?)
                              string/join)]
                   (some (fn [correction]
                           (or (string/includes? s correction)
                               (-> s
                                   string/lower-case
                                   (string/replace "\n" "")
                                   (string/replace #"\s+" " ")
                                   (string/includes? correction))))
                         corrections))))
       (reduce (fn [accl {:card/keys [language number]}]
                 (update accl language (fnil conj #{}) number))
               {})))

(defn- card-digivolution-requirements
  [cards]
  (->> cards
       (filter :card/digivolution-requirements)
       (remove (fn [{:card/keys [digivolution-requirements form level]}]
                 (cond-> (every? :digivolve/cost digivolution-requirements)
                   (and (string/includes? form "アプモン")
                        (> level 3))
                   (and (some :digivolve/form digivolution-requirements)))))
       (reduce (fn [accl {:card/keys [number]}]
                 (conj accl number))
               #{})
       sort))

(defn- card-block-icons
  [cards]
  (let [expected-block-icons {"ST1" nil
                              "ST2" nil
                              "ST3" nil
                              "BT1" nil
                              "BT2" nil
                              "BT3" nil
                              "ST4" nil
                              "ST5" nil
                              "ST6" nil
                              "BT4" nil
                              "BT5" nil
                              "ST7" 1
                              "ST8" 1
                              "BT6" 1
                              "EX1" 1
                              "BT7" 1
                              "ST9" 1
                              "ST10" 1
                              "BT8" 1
                              "EX2" 1
                              "BT9" 1
                              "ST12" 2
                              "ST13" 2
                              "BT10" 2
                              "EX3" 2
                              "BT11" 2
                              "BT12" 2
                              "ST14" 2
                              "EX4" 2
                              "RB1" 2
                              "BT13" 2
                              "ST15" 3
                              "ST16" 3
                              "BT14" 3
                              "LM" 3
                              "EX5" 3
                              "BT15" 3
                              "ST17" 3
                              "BT16" 3
                              "EX6" 3
                              "BT17" 3
                              "ST18" 4
                              "ST19" 4
                              "BT18" 4
                              "EX7" 4
                              "BT19" 4
                              "EX8" 4
                              "BT20" 4
                              "BT21" 5
                              "EX9" 5
                              "BT22" 5
                              "EX10" 5
                              "ST20" 5
                              "ST21" 5
                              "BT23" 5
                              "ST22" 5
                              "BT24" 5
                              "EX11" 5
                              "AD1" 5
                              "BD01" 6
                              "BT25" 6
                              "ST23" 6
                              "ST24" 6
                              "EX12" 6
                              "BT26" 6
                              "EX13" 6
                              "ST25" 6
                              "ST26" 6
                              "BT27" 6}
        saved-block-icons (->> (io/resource "block-icons.edn")
                               io/reader
                               (PushbackReader.)
                               edn/read
                               (into #{}))
        current-block-icons
        (->> cards
             (reduce (fn [accl {:card/keys [id number block-icon]}]
                       (cond-> accl
                         (or (< (or block-icon 0)
                                (or (get expected-block-icons
                                         (string/replace number #"\-[0-9]+" ""))
                                    0))
                             (and (contains? expected-block-icons
                                             (string/replace number #"\-[0-9]+" ""))
                                  (= block-icon 3)
                                  (string/includes? number
                                                    (format "%02d" 8)))
                             (and (not (contains? expected-block-icons
                                                  (string/replace number #"\-[0-9]+" "")))
                                  block-icon
                                  (string/includes? number
                                                    (format "%02d" block-icon)))
                             (and (> (or block-icon 0)
                                     (or (get expected-block-icons
                                              (string/replace number #"\-[0-9]+" ""))
                                         0))
                                  block-icon
                                  (string/includes? number
                                                    (format "%02d" block-icon))))
                         (update-in [number block-icon]
                                    (fnil conj #{})
                                    id)))
                     {})
             (into #{}))]
    (->> (set/difference current-block-icons
                         saved-block-icons)
         (remove (fn [[number card-ids]]
                   (set/subset? (-> card-ids
                                    vals
                                    first)
                                (-> (reduce (fn [accl [n ids]]
                                              (assoc accl n ids))
                                            {}
                                            saved-block-icons)
                                    (get number)
                                    vals
                                    first))))
         (into {}))))

(defn single-language-cards
  [cards]
  (->> cards
       (group-by :card/number)
       (reduce (fn [accl [_ xs]]
                 (if-let [{:card/keys [id language]
                           :as card} (when (= (count xs) 1)
                                       (first xs))]
                   (cond-> accl
                     (not= language "ja")
                     (conj id))
                   accl))
               [])))

(defn limitations
  [cards]
  (->> cards
       (filter (fn [{:card/keys [parallel-id limitations]}]
                 (and limitations
                      (zero? parallel-id))))
       (group-by :card/number)
       (reduce (fn [accl [number cards]]
                 (cond-> accl
                   (apply not= (map (comp count :card/limitations)
                                    cards))
                   (conj number)))
               [])
       sort))

(defn releases
  [cards]
  (->> cards
       (mapcat :card/releases)
       (into #{})
       (remove (fn [{:release/keys [genre product-uri image thumbnail]
                    :as release}]
                 (or (and image thumbnail)
                     (string/includes? (str product-uri)
                                       "/goods/")
                     (and genre
                          (string/starts-with? (:release/name release)
                                               genre))
                     (= genre "Others")
                     (= genre "プロモーションカード"))))))

(defn card-assertions
  [cards]
  (assert (empty? (card-values cards))
          (format "JA card values differ across languages:\n%s"
                  (card-values cards)))
  (assert (empty? (text-fields cards))
          (format "Card text fields differ across languages:\n%s"
                  (text-fields cards)))
  (assert (empty? (field-translations :card/form cards))
          (format "Card forms differ across languages:\n%s"
                  (field-translations :card/form cards)))
  (assert (= (field-translations :card/attribute cards)
             {"BT6-084" {:expected {"ja" "ウィルス種"
                                    "en" "Virus"
                                    "ko" "바이러스종"
                                    "zh-Hans" "病毒种"}
                         :errors {["card/en_BT6-084_P0" "Data"] "データ種"
                                  ["card/en_BT6-084_P1" "Data"] "データ種"
                                  ["card/en_BT6-084_P2" "Data"] "データ種"
                                  ["card/en_BT6-084_P3" "Data"] "データ種"
                                  ["card/en_BT6-084_P4" "Data"] "データ種"}}
              "BT7-083" {:expected
                         {"ja" "ウィルス種"
                          "en" "Virus"
                          "ko" "바이러스종"
                          "zh-Hans" "病毒种"},
                         :errors {["card/en_BT7-083_P0" "Data"] "データ種"}},
              "ST12-13" {:expected {"ja" "ウィルス種"
                                    "en" "Virus"
                                    "ko" "바이러스종"
                                    "zh-Hans" "病毒种"},
                         :errors {["card/en_ST12-13_P0" "Data"] "データ種",
                                  ["card/en_ST12-13_P1" "Data"] "データ種",
                                  ["card/en_ST12-13_P2" "Data"] "データ種"}}
              "BT23-077" {:expected {"ja" "データ種"
                                     "en" "Data"
                                     "ko" "데이터종"
                                     "zh-Hans" "数据种"},
                          :errors {["card/ja_BT23-077_P0" "ウィルス種"] "ウィルス種",
                                   ["card/zh-Hans_BT23-077_P0" "病毒种"] "ウィルス種"}}})
          (format "Card attributes differ across languages:\n%s"
                  (field-translations :card/attribute cards)))
  (assert (empty? (field-translations :card/rarity cards))
          (format "Card rarities differ across languages:\n%s"
                  (field-translations :card/rarity cards)))
  (assert (empty? (icon-translations cards))
          (format "Card icon translations do not match across languages:\n%s"
                  (icon-translations cards)))
  (assert (empty? (card-digivolution-requirements cards))
          (format "Card digivolution requirements have issues:\n%s"
                  (card-digivolution-requirements cards)))
  (assert (= (icons cards)
             {"BT10-099"
              {"card/en_BT10-099_P0" {:timing 3, :keyword-effect 1},
               "card/ja_BT10-099_P0" {:timing 3, :keyword-effect 1},
               "card/ko_BT10-099_P0" {:timing 3, :keyword-effect 1},
               "card/zh-Hans_BT10-099_P0" {:timing 3, :keyword-effect 3}},
              "BT11-054"
              {"card/en_BT11-054_P0"
               {:timing 2, :rule 1, :precondition 1, :keyword-effect 1},
               "card/en_BT11-054_P1"
               {:timing 2, :rule 1, :precondition 1, :keyword-effect 1},
               "card/ja_BT11-054_P0"
               {:timing 2, :rule 1, :precondition 1, :keyword-effect 1},
               "card/ko_BT11-054_P0"
               {:timing 2, :precondition 1, :keyword-effect 1},
               "card/zh-Hans_BT11-054_P0"
               {:timing 2, :rule 1, :precondition 1, :keyword-effect 1}},
              "BT16-058"
              {"card/en_BT16-058_P0" {:timing 5, :keyword-effect 3},
               "card/ja_BT16-058_P0" {:timing 5, :keyword-effect 3},
               "card/ja_BT16-058_P1" {:timing 5, :keyword-effect 3},
               "card/ko_BT16-058_P0" {:timing 5, :keyword-effect 3},
               "card/ko_BT16-058_P1" {:timing 5, :keyword-effect 2},
               "card/zh-Hans_BT16-058_P0" {:timing 5, :keyword-effect 3},
               "card/zh-Hans_BT16-058_P1" {:timing 5, :keyword-effect 3}},
              "EX4-057"
              {"card/en_EX4-057_P0"
               {:timing 3, :keyword-effect 2, :precondition 1},
               "card/en_EX4-057_P1"
               {:timing 3, :keyword-effect 1, :precondition 1},
               "card/ja_EX4-057_P0"
               {:timing 3, :keyword-effect 2, :precondition 1},
               "card/ja_EX4-057_P1"
               {:timing 3, :keyword-effect 1, :precondition 1},
               "card/ko_EX4-057_P0"
               {:timing 3, :keyword-effect 2, :precondition 1},
               "card/ko_EX4-057_P1"
               {:timing 3, :keyword-effect 1, :precondition 1},
               "card/zh-Hans_EX4-057_P0"
               {:timing 3, :keyword-effect 2, :precondition 1},
               "card/zh-Hans_EX4-057_P1"
               {:timing 3, :keyword-effect 1, :precondition 1}}})
          (format "Card icons differ across languages:\n%s"
                  (icons cards)))
  (assert (empty? (digixros-icons cards))
          (format "Card DigiXros icons are incorrectly the first match:\n%s"
                  (digixros-icons cards)))
  (assert (empty? (rules cards))
          (format "Card rules differ across languages:\n%s"
                  (rules cards)))
  (assert (= (card-errata cards)
             {"en" #{"BT3-111"
                     "BT8-097"
                     "P-071"
                     "BT10-086"
                     "BT4-041"
                     "P-115"
                     "BT10-093"
                     "EX1-073"
                     "EX3-023"}
              "ja" #{"BT6-084"
                     "EX1-001"
                     "BT10-058"
                     "BT7-083"
                     "BT9-073"
                     "BT7-005"
                     "EX11-025"
                     "BT10-092"
                     "BT7-055"
                     "BT11-099"
                     "BT10-051"
                     "BT7-049"}
              "zh-Hans" #{"LM-020"}})
          (format "Card errata not accounted for:\n%s"
                  (card-errata cards)))
  (assert (empty? (card-block-icons cards))
          (format "Card block icons may not be accurate:\n%s"
                  (card-block-icons cards)))
  (assert (empty? (mentions cards))
          (format "Card mentions are not equal across languages:\n%s"
                  (mentions cards)))
  (assert (empty? (limitations cards))
          (format "Card limitations are not equal across languages:\n%s"
                  (limitations cards)))
  (assert (empty? (->> (single-language-cards cards)
                       (remove #(contains? #{"card/en_LM-067_P0"
                                             "card/en_LM-066_P0"
                                             "card/en_LM-063_P0"
                                             "card/en_LM-068_P0"
                                             "card/en_LM-065_P0"
                                             "card/en_LM-064_P0"}
                                           %))))
          (format "Single language cards exist which need manual review:\n%s"
                  (single-language-cards cards)))
  (assert (empty? (releases cards))
          (format "Malformed releases:\n%s"
                  (into [] (releases cards))))
  (assert (empty? (dual-cards cards))
          (format "DUAL Cards are not equal across languages:\n%s"
                  (dual-cards cards)))
  cards)

(comment
  (->> dcg.db.core/*cards
       card-assertions)

  ;; Find duplicate images
  (letfn [(file-hash
            [^java.io.File file algorithm]
            (let [buffer (byte-array 8192)
                  digest (java.security.MessageDigest/getInstance algorithm)]
              (with-open [is (io/input-stream file)]
                (loop []
                  (let [read-bytes (.read is buffer)]
                    (when (pos? read-bytes)
                      (.update digest buffer 0 read-bytes)
                      (recur)))))
              (format "%064x" (BigInteger. 1 (.digest digest)))))]
    (->> ["en" "ja" "zh-Hans" "ko"]
         (mapcat (fn [lang]
                   (->> (io/file (format "resources/images/cards/%s/" lang))
                        file-seq
                        (remove (fn [^java.io.File f]
                                  (or (.isDirectory f)
                                      (= (.getName f)
                                         ".DS_Store"))))
                        sort
                        (partition-by (fn [^java.io.File f]
                                        [lang (-> (.getName f)
                                                  (string/replace ".png" "")
                                                  (string/replace #"_P\d+" ""))])))))
         (remove (fn [files]
                   (= (->> files
                           (map (fn [^java.io.File f]
                                  (file-hash f "SHA-256")))
                           (into #{})
                           count)
                      (count files))))))

  ;; Cards in DB that don't match images in filesystem
  (let [card-by-id (merge (->> (dcg.db.db/q '{:find [(pull ?c [:card/id
                                                               :card/language
                                                               :card/number
                                                               :card/parallel-id
                                                               {:card/image
                                                                [:image/path
                                                                 :image/source]}])]
                                              :where [[?c :card/id ?id]]})
                               (apply concat)
                               (reduce (fn [accl {:card/keys [id] :as card}]
                                         (assoc accl id card))
                                       {}))
                          (reduce (fn [accl {:card/keys [id] :as card}]
                                    (assoc accl id card))
                                  {}
                                  dcg.db.core/*cards))
        card-images (->> ["en" "ja" "zh-Hans" "ko"]
                         (map (fn [lang]
                                (->> (io/file (format "resources/images/cards/%s/" lang))
                                     file-seq
                                     (remove (fn [^java.io.File f]
                                               (or (.isDirectory f)
                                                   (= (.getName f)
                                                      ".DS_Store"))))
                                     sort
                                     (group-by (fn [^java.io.File f]
                                                 [lang (-> (.getName f)
                                                           (string/replace ".png" "")
                                                           (string/replace #"_P\d+" ""))])))))
                         (apply merge))
        possible-issues
        (->> card-by-id
             vals
             (sort-by (juxt :card/language
                            :card/number
                            :card/parallel-id))
             (partition-by :card/number)
             (remove (fn [cards]
                       (let [[{:card/keys [language number]}] cards]
                         (= (count cards)
                            (->> (get card-images [language number])
                                 (filter (fn [^java.io.File f]
                                           (string/includes? (.getPath f)
                                                             (format "%s/%s"
                                                                     language
                                                                     number))))
                                 count)))))
             (map (fn [cards]
                    (map :card/id cards))))]
    possible-issues)

  ;; Find missing panoramas
  (let [panoramas (with-open [in (-> (io/resource "panorama.edn")
                                     io/reader)]
                    (edn/read (PushbackReader. in)))
        numbers-by-language
        (->> panoramas
             flatten
             (map (fn [id]
                    (-> id
                        (string/replace "card/" "")
                        (string/split #"_"))))
             (reduce (fn [accl [language number parallel-id]]
                       (update accl
                               language
                               (fnil conj #{})
                               [number parallel-id]))
                     {}))
        [most-panoramas & rest-panoramas]
        (->> numbers-by-language
             (sort-by (comp count val) >))]
    (-> (reduce (fn [accl [language numbers]]
                  (let [[only-in-most only-in-least
                         _] (data/diff (last most-panoramas)
                                       numbers)]
                    (-> accl
                        (update (first most-panoramas)
                                (fnil (comp #(into #{} %) concat) [])
                                only-in-least)
                        (update language
                                (fnil (comp #(into #{} %) concat) [])
                                only-in-most))))
                {}
                rest-panoramas)
        (update-vals #(sort-by (juxt (comp (juxt count
                                                 identity)
                                           first)
                                     second)
                               %))))

  )
