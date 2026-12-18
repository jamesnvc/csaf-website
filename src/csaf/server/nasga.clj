(ns csaf.server.nasga
  (:require
   [clojure.set :as set]
   [clojure.string :as string]
   [org.httpkit.client :as http]
   [com.rpl.specter :as x]
   [jsonista.core :as json]
   [csaf.config :as config]
   [csaf.client.results :as results]
   [csaf.server.db :as db]))


(def mapper (json/object-mapper {:decode-key-fn keyword}))

(defn nasga-req
  [{:keys [method path body]}]
  (let [resp @(http/request
                (cond-> {:method method
                         :url (str "https://nasgascores.com/api" path)
                         :headers {"X-Api-Key" (config/conf :csaf/nasga-api-token)
                                   "Content-Type" "application/json"}}
                  (some? body) (assoc :body (json/write-value-as-string body))))]
    (when-not (<= 200 (:status resp) 299)
      (throw (ex-info "Error sending request to NASGA"
                      #:csaf-error{:body body
                                   :method method
                                   :path path
                                   :http-resp resp})))
    (-> resp :body (json/read-value mapper))))

(comment
  (nasga-req {:method :get :path "/athletes/classes"})
  ["Adaptive Seated Men"
   "Adaptive Seated Women"
   "Adaptive Standing: Lower Limb Loss Men"
   "Adaptive Standing: Neuro-Muscular Men"
   "Adaptive Standing: Neuro-Muscular Women"
   "Adaptive Standing: Upper Limb Loss Men"
   "Amateur Men A"
   "Amateur Men B"
   "Amateur Men C"
   "Amateur Men Novice"
   "Amateur Men Open"
   "Amateur Women A"
   "Amateur Women B"
   "Amateur Women C"
   "Amateur Women Novice"
   "Amateur Women Open"
   "Junior Men"
   "Junior Women"
   "Lightweight Amateur Men"
   "Lightweight Amateur Women"
   "Masters Lightweight Men"
   "Masters Lightweight Men 40-44"
   "Masters Lightweight Men 40-49"
   "Masters Lightweight Men 45-49"
   "Masters Lightweight Men 50+"
   "Masters Lightweight Women"
   "Masters Lightweight Women 40-49"
   "Masters Lightweight Women 50+"
   "Masters Men"
   "Masters Men 40-44"
   "Masters Men 40-49"
   "Masters Men 40+"
   "Masters Men 45-49"
   "Masters Men 50-54"
   "Masters Men 50-59"
   "Masters Men 50+"
   "Masters Men 55-59"
   "Masters Men 60-64"
   "Masters Men 60-69"
   "Masters Men 60+"
   "Masters Men 65-69"
   "Masters Men 70-79"
   "Masters Men 80+"
   "Masters Women"
   "Masters Women 40-44"
   "Masters Women 40-49"
   "Masters Women 40+"
   "Masters Women 45-49"
   "Masters Women 50-54"
   "Masters Women 50-59"
   "Masters Women 50+"
   "Masters Women 55-59"
   "Masters Women 60-64"
   "Masters Women 60-69"
   "Masters Women 60+"
   "Masters Women 65-69"
   "Masters Women 70+"
   "Pro Men"
   "Pro Women"
   "Pro/Am Men"
   "Pro/Am Women"
   "Super Amateur Men A"
   "Women Lightweight"
   ]
  )

(def class-csaf->nasga
  {"open" "Pro/Am Men"
   "masters" "Masters Men"
   "lightweight" "Lightweight Amateur Men"
   "lightweightmasters" "Masters Lightweight Men"
   "juniors" "Junior Men"
   "womens" "Pro/Am Women"
   "womensmaster" "Masters Women"
   "womenslightweight" "Lightweight Amateur Women"
   "womenslightweightmaster" "Masters Lightweight Women"
   "womensyouth" nil ; "Amateur Women Novice"?
   "amateurs" "Amateur Men Open"
   "womensjunior" "Junior Women"
   "youth" nil ; "Amateur Men Novice"?
   "masters50+" "Masters Men 50+"
   "masters60+" "Masters Men 60+"
   "womensmaster50+" "Masters Women 50+"
   "womensmaster60+" "Masters Women 60+"
   "lightweightmasters50+" "Masters Lightweight Men 50+"
   "lightweightmasters60+" "Masters Lightweight Men 60+"
   "womenslightweightmaster50+" "Masters Lightweight Women 50+"
   "womenslightweightmaster60+" "Masters Lightweight Women 60+"
   })

(defn game-classes
  [game]
  (->> game
       (x/select
         [:results x/MAP-VALS :game-member-results/class])
       set
       (map (fn [cls]
              {:className (class-csaf->nasga cls)}))))

(defn game-results-by-class
  [game]
  (->> game
       (x/select [:results x/MAP-VALS])
       (group-by :game-member-results/class)
       (x/select
         [x/ALL
          (x/view
            (fn [[cls results]]
              {:isCustom (nil? (class-csaf->nasga cls))
               :className (or (class-csaf->nasga cls) (results/display-class cls))
               :caber (when-let [{:game-member-results/keys [weight distance-inches]}
                                 (x/select-any
                                   [x/ALL :events (x/must (x/keypath "caber"))]
                                   results)]
                        {:lengthFt (/ (float distance-inches) 12)
                         :weightLb (float weight)})
               :athletes (->> results
                              (sort-by :game-results-placing/placing)
                              (map
                                (fn [result]
                                  (->
                                    (x/transform
                                      x/MAP-VALS
                                      (fn [res]
                                        (if (= (:game-member-results/event res)
                                               "caber")
                                          (results/display-clock
                                            (:game-member-results/clock-minutes res))
                                          (-> (results/display-distance
                                                (:game-member-results/distance-inches res))
                                              (string/replace "′" "'")
                                              (string/replace "″" "\""))))
                                      (set/rename-keys
                                        (:events result)
                                        {"lhmr" "lh" "hhmr" "hh"}))
                                    (assoc
                                      :scoreId 0
                                      :athleteId 0 ; or find from /api/athletes/search?q= (0 searches)
                                      :place (:game-results-placing/placing result)
                                      :name (str (:members/first-name result)
                                                 " "
                                                 (:members/last-name result))
                                        ; :isPro ?? for "Pro/Am" (open in CSAF?) specifiy who is which...but do we know?
                                      )))))}))])))

(comment

  (-> (db/games-history {:year 2026})
      #_(get-in ["2026-05-17" 596])
      (get-in ["2026-09-19" 605])
      (game-results-by-class))
  )

(defn upload-game!
  [date game]
  (let [game-resp (nasga-req {:method :post
                              :path "/games"
                              :body {:eventName (:games/name game)
                                     :startDate date
                                     :measurementSystem "imperial"
                                     :organization "CSAF"
                                     :classes (game-classes game)}})]
    (nasga-req {:method :put
                :path (str "/games/" (:id game-resp) "/scores/bulk")
                :body {:classes
                       (game-results-by-class game)}})))

(defn upload-games-query!
  [q]
  (doseq [[date games] (db/games-history q)
          [id game] games]
    (prn "UPLOADING " date id (:games/name game))
    (try
      (upload-game! date game)
      (catch clojure.lang.ExceptionInfo ex
        (prn "Failed to upload" id ex)))))

(comment

  (upload-games-query! {:year 2026})

  (doseq [id (range 16658 16671)]
    (try
      (nasga-req {:method :delete
                  :path (str "/games/" id)})
      (catch clojure.lang.ExceptionInfo ex
        (prn "Failed to delete " id ex))))
  )

(comment
  (db/games-history {:year 2026})
  (-> (db/games-history {:year 2026})
      (get-in ["2026-05-17" 596])
      (game-classes))
  #_(upload-game!
    "2026-05-17"
    (-> (db/games-history {:year 2026})
        (get-in ["2026-05-17" 596])))
  (-> (db/games-history {:year 2026})
      (get-in ["2026-05-17" 596]))
  {:games/name "Victoria International Heavy Events Challenge Women's World Championships"
   :results {1661 {:members/id 1661
                   :members/first-name "Tristan"
                   :members/last-name "Swanson"
                   :game-results-placing/placing 6
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 625.5924M
                                                        :clock-minutes nil
                                                        :distance-inches 132.0M
                                                        :weight 56.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 498.6631M
                                                         :clock-minutes nil
                                                         :distance-inches 279.8M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 515.5251M
                                                         :clock-minutes nil
                                                         :distance-inches 564.5M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 565.6452M
                                                         :clock-minutes nil
                                                         :distance-inches 1006.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 549.4297M
                                                            :clock-minutes nil
                                                            :distance-inches 289.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 508.6455M
                                                         :clock-minutes nil
                                                         :distance-inches 353.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 534.8123M
                                                         :clock-minutes nil
                                                         :distance-inches 783.5M
                                                         :weight 22.00M}}}
             1794 {:members/id 1794
                   :members/first-name "Carrie"
                   :members/last-name "Beaton"
                   :game-results-placing/placing 3
                   :game-member-results/class "womensmaster"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womensmaster"
                                                        :score 800.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 168.0M
                                                        :weight 21.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womensmaster"
                                                          :score 411.2064M
                                                          :clock-minutes 60
                                                          :distance-inches 168.0M
                                                          :weight 37.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womensmaster"
                                                         :score 710.3718M
                                                         :clock-minutes nil
                                                         :distance-inches 363.0M
                                                         :weight 21.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womensmaster"
                                                         :score 472.3716M
                                                         :clock-minutes nil
                                                         :distance-inches 483.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womensmaster"
                                                         :score 605.8091M
                                                         :clock-minutes nil
                                                         :distance-inches 730.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womensmaster"
                                                            :score 587.3016M
                                                            :clock-minutes nil
                                                            :distance-inches 259.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womensmaster"
                                                         :score 603.5026M
                                                         :clock-minutes nil
                                                         :distance-inches 335.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womensmaster"
                                                         :score 566.4234M
                                                         :clock-minutes nil
                                                         :distance-inches 582.0M
                                                         :weight 16.00M}}}
             1305 {:members/id 1305
                   :members/first-name "Jesse"
                   :members/last-name "Lawrence"
                   :game-results-placing/placing 3
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 568.7204M
                                                        :clock-minutes nil
                                                        :distance-inches 120.0M
                                                        :weight 56.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "amateurs"
                                                          :score 539.3314M
                                                          :clock-minutes 60
                                                          :distance-inches 168.0M
                                                          :weight 78.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 347.5936M
                                                         :clock-minutes nil
                                                         :distance-inches 195.0M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 461.1872M
                                                         :clock-minutes nil
                                                         :distance-inches 505.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 522.3503M
                                                         :clock-minutes nil
                                                         :distance-inches 929.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 502.8517M
                                                            :clock-minutes nil
                                                            :distance-inches 264.5M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 476.9452M
                                                         :clock-minutes nil
                                                         :distance-inches 331.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 478.4983M
                                                         :clock-minutes nil
                                                         :distance-inches 701.0M
                                                         :weight 22.00M}}}
             1797 {:members/id 1797
                   :members/first-name "Dean"
                   :members/last-name "Gillis"
                   :game-results-placing/placing 2
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 0.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 156.0M
                                                        :weight 21.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womens"
                                                          :score 411.2064M
                                                          :clock-minutes 660
                                                          :distance-inches 168.0M
                                                          :weight 37.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 0.0000M
                                                         :clock-minutes nil
                                                         :distance-inches 336.0M
                                                         :weight 21.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 486.0636M
                                                         :clock-minutes nil
                                                         :distance-inches 497.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 654.6185M
                                                         :clock-minutes nil
                                                         :distance-inches 815.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 613.3787M
                                                            :clock-minutes nil
                                                            :distance-inches 270.5M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 650.0000M
                                                         :clock-minutes nil
                                                         :distance-inches 363.5M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 631.7777M
                                                         :clock-minutes nil
                                                         :distance-inches 652.5M
                                                         :weight 16.00M}}}
             1185 {:members/id 1185
                   :members/first-name "Pamela"
                   :members/last-name "Turnbull"
                   :game-results-placing/placing 1
                   :game-member-results/class "womensmaster60+"
                   :events {"caber" #:game-member-results{:event "caber"
                                                          :class "womensmaster60+"
                                                          :score 441.2064M
                                                          :clock-minutes 720
                                                          :distance-inches 168.0M
                                                          :weight 37.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womensmaster60+"
                                                         :score 765.8380M
                                                         :clock-minutes nil
                                                         :distance-inches 477.5M
                                                         :weight 14.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womensmaster60+"
                                                         :score 772.0588M
                                                         :clock-minutes nil
                                                         :distance-inches 630.0M
                                                         :weight 9.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womensmaster60+"
                                                         :score 843.1864M
                                                         :clock-minutes nil
                                                         :distance-inches 841.5M
                                                         :weight 9.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womensmaster60+"
                                                            :score 758.1227M
                                                            :clock-minutes nil
                                                            :distance-inches 210.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womensmaster60+"
                                                         :score 776.7442M
                                                         :clock-minutes nil
                                                         :distance-inches 267.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womensmaster60+"
                                                         :score 869.8496M
                                                         :clock-minutes nil
                                                         :distance-inches 665.0M
                                                         :weight 12.00M}}}
             1242 {:members/id 1242
                   :members/first-name "Dylan"
                   :members/last-name "Cameron"
                   :game-results-placing/placing 2
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 682.4645M
                                                        :clock-minutes nil
                                                        :distance-inches 144.0M
                                                        :weight 56.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "amateurs"
                                                          :score 685.8430M
                                                          :clock-minutes 660
                                                          :distance-inches 192.0M
                                                          :weight 110.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 647.9501M
                                                         :clock-minutes nil
                                                         :distance-inches 363.5M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 596.3470M
                                                         :clock-minutes nil
                                                         :distance-inches 653.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 669.3843M
                                                         :clock-minutes nil
                                                         :distance-inches 1190.5M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 618.8213M
                                                            :clock-minutes nil
                                                            :distance-inches 325.5M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 610.9510M
                                                         :clock-minutes nil
                                                         :distance-inches 424.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 639.5904M
                                                         :clock-minutes nil
                                                         :distance-inches 937.0M
                                                         :weight 22.00M}}}
             1796 {:members/id 1796
                   :members/first-name "Keenan"
                   :members/last-name "Burkinshaw"
                   :game-results-placing/placing 3
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 0.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 132.0M
                                                        :weight 42.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "amateurs"
                                                          :score 509.3314M
                                                          :clock-minutes 600
                                                          :distance-inches 168.0M
                                                          :weight 78.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 0.0000M
                                                         :clock-minutes nil
                                                         :distance-inches 276.5M
                                                         :weight 42.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 344.7489M
                                                         :clock-minutes nil
                                                         :distance-inches 377.5M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 504.9199M
                                                         :clock-minutes nil
                                                         :distance-inches 898.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 418.2510M
                                                            :clock-minutes nil
                                                            :distance-inches 220.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 425.0720M
                                                         :clock-minutes nil
                                                         :distance-inches 295.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 470.3072M
                                                         :clock-minutes nil
                                                         :distance-inches 689.0M
                                                         :weight 22.00M}}}
             186 {:members/id 186
                  :members/first-name "Carl"
                  :members/last-name "Jensen"
                  :game-results-placing/placing 9
                  :game-member-results/class "masters"
                  :events {"hwfd" #:game-member-results{:event "hwfd"
                                                        :class "masters"
                                                        :score 340.7620M
                                                        :clock-minutes nil
                                                        :distance-inches 237.0M
                                                        :weight 42.00M}
                           "lwfd" #:game-member-results{:event "lwfd"
                                                        :class "masters"
                                                        :score 373.1707M
                                                        :clock-minutes nil
                                                        :distance-inches 382.5M
                                                        :weight 28.00M}
                           "lhmr" #:game-member-results{:event "lhmr"
                                                        :class "masters"
                                                        :score 427.1523M
                                                        :clock-minutes nil
                                                        :distance-inches 709.5M
                                                        :weight 16.00M}
                           "braemar" #:game-member-results{:event "braemar"
                                                           :class "masters"
                                                           :score 457.2565M
                                                           :clock-minutes nil
                                                           :distance-inches 230.0M
                                                           :weight 26.60M}
                           "open" #:game-member-results{:event "open"
                                                        :class "masters"
                                                        :score 507.6142M
                                                        :clock-minutes nil
                                                        :distance-inches 300.0M
                                                        :weight 17.00M}
                           "hhmr" #:game-member-results{:event "hhmr"
                                                        :class "masters"
                                                        :score 425.6062M
                                                        :clock-minutes nil
                                                        :distance-inches 579.3M
                                                        :weight 22.00M}}}
             1660 {:members/id 1660
                   :members/first-name "Robert"
                   :members/last-name "Awai"
                   :game-results-placing/placing 11
                   :game-member-results/class "masters"
                   :events {"hwfd" #:game-member-results{:event "hwfd"
                                                         :class "masters"
                                                         :score 322.7894M
                                                         :clock-minutes nil
                                                         :distance-inches 224.5M
                                                         :weight 42.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "masters"
                                                         :score 340.4878M
                                                         :clock-minutes nil
                                                         :distance-inches 349.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "masters"
                                                         :score 419.3257M
                                                         :clock-minutes nil
                                                         :distance-inches 696.5M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "masters"
                                                            :score 402.5845M
                                                            :clock-minutes nil
                                                            :distance-inches 202.5M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "masters"
                                                         :score 439.9323M
                                                         :clock-minutes nil
                                                         :distance-inches 260.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "masters"
                                                         :score 376.9287M
                                                         :clock-minutes nil
                                                         :distance-inches 513.0M
                                                         :weight 22.00M}}}
             1735 {:members/id 1735
                   :members/first-name "Sarah"
                   :members/last-name "Bliven"
                   :game-results-placing/placing 1
                   :game-member-results/class "womensmaster"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 735.8491M
                                                        :clock-minutes nil
                                                        :distance-inches 156.0M
                                                        :weight 28.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womens"
                                                          :score 473.8372M
                                                          :clock-minutes 720
                                                          :distance-inches 180.0M
                                                          :weight 40.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 798.1651M
                                                         :clock-minutes nil
                                                         :distance-inches 435.0M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 688.0196M
                                                         :clock-minutes nil
                                                         :distance-inches 703.5M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 804.0161M
                                                         :clock-minutes nil
                                                         :distance-inches 1001.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 743.7642M
                                                            :clock-minutes nil
                                                            :distance-inches 328.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 699.6516M
                                                         :clock-minutes nil
                                                         :distance-inches 392.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 879.6475M
                                                         :clock-minutes nil
                                                         :distance-inches 908.5M
                                                         :weight 16.00M}}}
             1580 {:members/id 1580
                   :members/first-name "Alexis"
                   :members/last-name "Johnson"
                   :game-results-placing/placing 2
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 905.6604M
                                                        :clock-minutes nil
                                                        :distance-inches 192.0M
                                                        :weight 28.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womens"
                                                          :score 478.5320M
                                                          :clock-minutes 180
                                                          :distance-inches 195.0M
                                                          :weight 61.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 956.4220M
                                                         :clock-minutes nil
                                                         :distance-inches 521.3M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 914.1809M
                                                         :clock-minutes nil
                                                         :distance-inches 934.8M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 964.2570M
                                                         :clock-minutes nil
                                                         :distance-inches 1200.5M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 904.7619M
                                                            :clock-minutes nil
                                                            :distance-inches 399.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 899.1289M
                                                         :clock-minutes nil
                                                         :distance-inches 506.5M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 985.6700M
                                                         :clock-minutes nil
                                                         :distance-inches 1018.0M
                                                         :weight 16.00M}}}
             1713 {:members/id 1713
                   :members/first-name "Ryan"
                   :members/last-name "Lawless"
                   :game-results-placing/placing 6
                   :game-member-results/class "amateurs"
                   :events {"caber" #:game-member-results{:event "caber"
                                                          :class "amateurs"
                                                          :score 561.8314M
                                                          :clock-minutes 705
                                                          :distance-inches 168.0M
                                                          :weight 78.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 458.1105M
                                                         :clock-minutes nil
                                                         :distance-inches 257.0M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 431.0502M
                                                         :clock-minutes nil
                                                         :distance-inches 472.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 476.2440M
                                                         :clock-minutes nil
                                                         :distance-inches 847.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 459.1255M
                                                            :clock-minutes nil
                                                            :distance-inches 241.5M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 483.4294M
                                                         :clock-minutes nil
                                                         :distance-inches 335.5M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 440.6143M
                                                         :clock-minutes nil
                                                         :distance-inches 645.5M
                                                         :weight 22.00M}}}
             1250 {:members/id 1250
                   :members/first-name "Alisha"
                   :members/last-name "Thompson"
                   :game-results-placing/placing 4
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 679.2453M
                                                        :clock-minutes nil
                                                        :distance-inches 144.0M
                                                        :weight 28.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womens"
                                                          :score 477.5872M
                                                          :clock-minutes 690
                                                          :distance-inches 180.0M
                                                          :weight 46.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 744.9541M
                                                         :clock-minutes nil
                                                         :distance-inches 406.0M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 647.9218M
                                                         :clock-minutes nil
                                                         :distance-inches 662.5M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 679.9197M
                                                         :clock-minutes nil
                                                         :distance-inches 846.5M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 606.5760M
                                                            :clock-minutes nil
                                                            :distance-inches 267.5M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 565.5052M
                                                         :clock-minutes nil
                                                         :distance-inches 315.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 659.8567M
                                                         :clock-minutes nil
                                                         :distance-inches 681.5M
                                                         :weight 16.00M}}}
             1722 {:members/id 1722
                   :members/first-name "Amos"
                   :members/last-name "Grigg"
                   :game-results-placing/placing 1
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 568.7204M
                                                        :clock-minutes nil
                                                        :distance-inches 120.0M
                                                        :weight 56.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "amateurs"
                                                          :score 569.3314M
                                                          :clock-minutes 720
                                                          :distance-inches 168.0M
                                                          :weight 78.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 460.7843M
                                                         :clock-minutes nil
                                                         :distance-inches 258.5M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 384.9315M
                                                         :clock-minutes nil
                                                         :distance-inches 421.5M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 522.3503M
                                                         :clock-minutes nil
                                                         :distance-inches 929.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 461.9772M
                                                            :clock-minutes nil
                                                            :distance-inches 243.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 466.8588M
                                                         :clock-minutes nil
                                                         :distance-inches 324.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 494.8805M
                                                         :clock-minutes nil
                                                         :distance-inches 725.0M
                                                         :weight 22.00M}}}
             1559 {:members/id 1559
                   :members/first-name "Kerry"
                   :members/last-name "Bentley"
                   :game-results-placing/placing 2
                   :game-member-results/class "womensmaster"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womensmaster"
                                                        :score 914.2857M
                                                        :clock-minutes nil
                                                        :distance-inches 192.0M
                                                        :weight 21.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womensmaster"
                                                          :score 466.3372M
                                                          :clock-minutes 705
                                                          :distance-inches 180.0M
                                                          :weight 40.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womensmaster"
                                                         :score 700.5871M
                                                         :clock-minutes nil
                                                         :distance-inches 358.0M
                                                         :weight 21.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womensmaster"
                                                         :score 529.0954M
                                                         :clock-minutes nil
                                                         :distance-inches 541.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womensmaster"
                                                         :score 612.4481M
                                                         :clock-minutes nil
                                                         :distance-inches 738.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womensmaster"
                                                            :score 530.6122M
                                                            :clock-minutes nil
                                                            :distance-inches 234.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womensmaster"
                                                         :score 569.3520M
                                                         :clock-minutes nil
                                                         :distance-inches 315.5M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womensmaster"
                                                         :score 580.5353M
                                                         :clock-minutes nil
                                                         :distance-inches 596.5M
                                                         :weight 16.00M}}}
             1252 {:members/id 1252
                   :members/first-name "Jamie"
                   :members/last-name "Clark"
                   :game-results-placing/placing 10
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 679.2453M
                                                        :clock-minutes nil
                                                        :distance-inches 144.0M
                                                        :weight 28.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womens"
                                                          :score 508.5320M
                                                          :clock-minutes 120
                                                          :distance-inches 195.0M
                                                          :weight 61.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 708.2569M
                                                         :clock-minutes nil
                                                         :distance-inches 386.0M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 665.5257M
                                                         :clock-minutes nil
                                                         :distance-inches 680.5M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 789.1566M
                                                         :clock-minutes nil
                                                         :distance-inches 982.5M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 727.8912M
                                                            :clock-minutes nil
                                                            :distance-inches 321.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 744.9477M
                                                         :clock-minutes nil
                                                         :distance-inches 418.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 787.6646M
                                                         :clock-minutes nil
                                                         :distance-inches 813.5M
                                                         :weight 16.00M}}}
             646 {:members/id 646
                  :members/first-name "Bret"
                  :members/last-name "Lathrop"
                  :game-results-placing/placing 6
                  :game-member-results/class "masters"
                  :events {"wob" #:game-member-results{:event "wob"
                                                       :class "masters"
                                                       :score 550.0000M
                                                       :clock-minutes nil
                                                       :distance-inches 132.0M
                                                       :weight 42.00M}
                           "hwfd" #:game-member-results{:event "hwfd"
                                                        :class "masters"
                                                        :score 534.8670M
                                                        :clock-minutes nil
                                                        :distance-inches 372.0M
                                                        :weight 42.00M}
                           "lwfd" #:game-member-results{:event "lwfd"
                                                        :class "masters"
                                                        :score 485.8537M
                                                        :clock-minutes nil
                                                        :distance-inches 498.0M
                                                        :weight 28.00M}
                           "lhmr" #:game-member-results{:event "lhmr"
                                                        :class "masters"
                                                        :score 541.8423M
                                                        :clock-minutes nil
                                                        :distance-inches 900.0M
                                                        :weight 16.00M}
                           "braemar" #:game-member-results{:event "braemar"
                                                           :class "masters"
                                                           :score 451.2922M
                                                           :clock-minutes nil
                                                           :distance-inches 227.0M
                                                           :weight 26.60M}
                           "open" #:game-member-results{:event "open"
                                                        :class "masters"
                                                        :score 483.9255M
                                                        :clock-minutes nil
                                                        :distance-inches 286.0M
                                                        :weight 17.00M}
                           "hhmr" #:game-member-results{:event "hhmr"
                                                        :class "masters"
                                                        :score 533.4313M
                                                        :clock-minutes nil
                                                        :distance-inches 726.0M
                                                        :weight 22.00M}}}
             1793 {:members/id 1793
                   :members/first-name "Michael"
                   :members/last-name "Beaton"
                   :game-results-placing/placing 3
                   :game-member-results/class "masters"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "masters"
                                                        :score 650.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 156.0M
                                                        :weight 42.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "masters"
                                                          :score 546.0901M
                                                          :clock-minutes 660
                                                          :distance-inches 186.0M
                                                          :weight 69.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "masters"
                                                         :score 494.6082M
                                                         :clock-minutes nil
                                                         :distance-inches 344.0M
                                                         :weight 42.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "masters"
                                                         :score 512.1951M
                                                         :clock-minutes nil
                                                         :distance-inches 525.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "masters"
                                                         :score 622.5166M
                                                         :clock-minutes nil
                                                         :distance-inches 1034.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "masters"
                                                            :score 507.4553M
                                                            :clock-minutes nil
                                                            :distance-inches 255.3M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "masters"
                                                         :score 590.5245M
                                                         :clock-minutes nil
                                                         :distance-inches 349.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "masters"
                                                         :score 612.0500M
                                                         :clock-minutes nil
                                                         :distance-inches 833.0M
                                                         :weight 22.00M}}}
             1144 {:members/id 1144
                   :members/first-name "Emily"
                   :members/last-name "Adams"
                   :game-results-placing/placing 3
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 905.6604M
                                                        :clock-minutes nil
                                                        :distance-inches 192.0M
                                                        :weight 28.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womens"
                                                          :score 553.5320M
                                                          :clock-minutes 690
                                                          :distance-inches 195.0M
                                                          :weight 61.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 984.4037M
                                                         :clock-minutes nil
                                                         :distance-inches 536.5M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 855.7457M
                                                         :clock-minutes nil
                                                         :distance-inches 875.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 840.9639M
                                                         :clock-minutes nil
                                                         :distance-inches 1047.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 841.2698M
                                                            :clock-minutes nil
                                                            :distance-inches 371.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 854.7038M
                                                         :clock-minutes nil
                                                         :distance-inches 481.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 817.6801M
                                                         :clock-minutes nil
                                                         :distance-inches 844.5M
                                                         :weight 16.00M}}}
             856 {:members/id 856
                  :members/first-name "Adriane"
                  :members/last-name "Wilson"
                  :game-results-placing/placing 7
                  :game-member-results/class "womens"
                  :events {"wob" #:game-member-results{:event "wob"
                                                       :class "womens"
                                                       :score 792.4528M
                                                       :clock-minutes nil
                                                       :distance-inches 168.0M
                                                       :weight 28.00M}
                           "caber" #:game-member-results{:event "caber"
                                                         :class "womens"
                                                         :score 553.5320M
                                                         :clock-minutes 750
                                                         :distance-inches 195.0M
                                                         :weight 61.00M}
                           "hwfd" #:game-member-results{:event "hwfd"
                                                        :class "womens"
                                                        :score 865.1376M
                                                        :clock-minutes nil
                                                        :distance-inches 471.5M
                                                        :weight 28.00M}
                           "lwfd" #:game-member-results{:event "lwfd"
                                                        :class "womens"
                                                        :score 853.7897M
                                                        :clock-minutes nil
                                                        :distance-inches 873.0M
                                                        :weight 14.00M}
                           "lhmr" #:game-member-results{:event "lhmr"
                                                        :class "womens"
                                                        :score 829.7189M
                                                        :clock-minutes nil
                                                        :distance-inches 1033.0M
                                                        :weight 12.00M}
                           "braemar" #:game-member-results{:event "braemar"
                                                           :class "womens"
                                                           :score 853.7415M
                                                           :clock-minutes nil
                                                           :distance-inches 376.5M
                                                           :weight 13.40M}
                           "open" #:game-member-results{:event "open"
                                                        :class "womens"
                                                        :score 884.3206M
                                                        :clock-minutes nil
                                                        :distance-inches 498.0M
                                                        :weight 8.80M}
                           "hhmr" #:game-member-results{:event "hhmr"
                                                        :class "womens"
                                                        :score 767.3315M
                                                        :clock-minutes nil
                                                        :distance-inches 792.5M
                                                        :weight 16.00M}}}
             1145 {:members/id 1145
                   :members/first-name "Felicia"
                   :members/last-name "Baker"
                   :game-results-placing/placing 4
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 849.0566M
                                                        :clock-minutes nil
                                                        :distance-inches 180.0M
                                                        :weight 28.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womens"
                                                          :score 538.5320M
                                                          :clock-minutes 60
                                                          :distance-inches 195.0M
                                                          :weight 61.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 910.0917M
                                                         :clock-minutes nil
                                                         :distance-inches 496.0M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 860.1467M
                                                         :clock-minutes nil
                                                         :distance-inches 879.5M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 910.4418M
                                                         :clock-minutes nil
                                                         :distance-inches 1133.5M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 839.0023M
                                                            :clock-minutes nil
                                                            :distance-inches 370.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 824.2160M
                                                         :clock-minutes nil
                                                         :distance-inches 463.5M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 925.6390M
                                                         :clock-minutes nil
                                                         :distance-inches 956.0M
                                                         :weight 16.00M}}}
             48 {:members/id 48
                 :members/first-name "Natasha"
                 :members/last-name "Little"
                 :game-results-placing/placing 5
                 :game-member-results/class "womens"
                 :events {"wob" #:game-member-results{:event "wob"
                                                      :class "womens"
                                                      :score 622.6415M
                                                      :clock-minutes nil
                                                      :distance-inches 132.0M
                                                      :weight 28.00M}
                          "caber" #:game-member-results{:event "caber"
                                                        :class "womens"
                                                        :score 462.5872M
                                                        :clock-minutes 660
                                                        :distance-inches 180.0M
                                                        :weight 46.00M}
                          "hwfd" #:game-member-results{:event "hwfd"
                                                       :class "womens"
                                                       :score 608.2569M
                                                       :clock-minutes nil
                                                       :distance-inches 331.5M
                                                       :weight 28.00M}
                          "lwfd" #:game-member-results{:event "lwfd"
                                                       :class "womens"
                                                       :score 537.8973M
                                                       :clock-minutes nil
                                                       :distance-inches 550.0M
                                                       :weight 14.00M}
                          "lhmr" #:game-member-results{:event "lhmr"
                                                       :class "womens"
                                                       :score 550.2008M
                                                       :clock-minutes nil
                                                       :distance-inches 685.0M
                                                       :weight 12.00M}
                          "braemar" #:game-member-results{:event "braemar"
                                                          :class "womens"
                                                          :score 596.3719M
                                                          :clock-minutes nil
                                                          :distance-inches 263.0M
                                                          :weight 13.40M}
                          "open" #:game-member-results{:event "open"
                                                       :class "womens"
                                                       :score 622.9965M
                                                       :clock-minutes nil
                                                       :distance-inches 348.0M
                                                       :weight 8.80M}
                          "hhmr" #:game-member-results{:event "hhmr"
                                                       :class "womens"
                                                       :score 551.8977M
                                                       :clock-minutes nil
                                                       :distance-inches 570.0M
                                                       :weight 16.00M}}}
             1557 {:members/id 1557
                   :members/first-name "Nic"
                   :members/last-name "Renyard"
                   :game-results-placing/placing 1
                   :game-member-results/class "open"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "open"
                                                        :score 909.9526M
                                                        :clock-minutes nil
                                                        :distance-inches 192.0M
                                                        :weight 56.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "open"
                                                          :score 760.6105M
                                                          :clock-minutes 720
                                                          :distance-inches 228.0M
                                                          :weight 102.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "open"
                                                         :score 857.3975M
                                                         :clock-minutes nil
                                                         :distance-inches 481.0M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "open"
                                                         :score 923.2877M
                                                         :clock-minutes nil
                                                         :distance-inches 1011.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "open"
                                                         :score 840.0337M
                                                         :clock-minutes nil
                                                         :distance-inches 1494.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "open"
                                                            :score 849.8099M
                                                            :clock-minutes nil
                                                            :distance-inches 447.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "open"
                                                         :score 824.9280M
                                                         :clock-minutes nil
                                                         :distance-inches 572.5M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "open"
                                                         :score 828.6689M
                                                         :clock-minutes nil
                                                         :distance-inches 1214.0M
                                                         :weight 22.00M}}}
             1435 {:members/id 1435
                   :members/first-name "Meagan"
                   :members/last-name "McKee"
                   :game-results-placing/placing 1
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 905.6604M
                                                        :clock-minutes nil
                                                        :distance-inches 192.0M
                                                        :weight 28.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womens"
                                                          :score 553.5320M
                                                          :clock-minutes 750
                                                          :distance-inches 195.0M
                                                          :weight 61.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 891.7431M
                                                         :clock-minutes nil
                                                         :distance-inches 486.0M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 881.1736M
                                                         :clock-minutes nil
                                                         :distance-inches 901.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 1018.4739M
                                                         :clock-minutes nil
                                                         :distance-inches 1268.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 877.5510M
                                                            :clock-minutes nil
                                                            :distance-inches 387.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 851.2195M
                                                         :clock-minutes nil
                                                         :distance-inches 479.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 999.2254M
                                                         :clock-minutes nil
                                                         :distance-inches 1032.0M
                                                         :weight 16.00M}}}
             673 {:members/id 673
                  :members/first-name "Alex"
                  :members/last-name "Norman-Ross"
                  :game-results-placing/placing 2
                  :game-member-results/class "womens"
                  :events {"wob" #:game-member-results{:event "wob"
                                                       :class "womens"
                                                       :score 735.8491M
                                                       :clock-minutes nil
                                                       :distance-inches 156.0M
                                                       :weight 28.00M}
                           "caber" #:game-member-results{:event "caber"
                                                         :class "womens"
                                                         :score 492.5872M
                                                         :clock-minutes 720
                                                         :distance-inches 180.0M
                                                         :weight 46.00M}
                           "hwfd" #:game-member-results{:event "hwfd"
                                                        :class "womens"
                                                        :score 680.7339M
                                                        :clock-minutes nil
                                                        :distance-inches 371.0M
                                                        :weight 28.00M}
                           "lwfd" #:game-member-results{:event "lwfd"
                                                        :class "womens"
                                                        :score 674.8166M
                                                        :clock-minutes nil
                                                        :distance-inches 690.0M
                                                        :weight 14.00M}
                           "lhmr" #:game-member-results{:event "lhmr"
                                                        :class "womens"
                                                        :score 675.5020M
                                                        :clock-minutes nil
                                                        :distance-inches 841.0M
                                                        :weight 12.00M}
                           "braemar" #:game-member-results{:event "braemar"
                                                           :class "womens"
                                                           :score 639.4558M
                                                           :clock-minutes nil
                                                           :distance-inches 282.0M
                                                           :weight 13.40M}
                           "open" #:game-member-results{:event "open"
                                                        :class "womens"
                                                        :score 612.5436M
                                                        :clock-minutes nil
                                                        :distance-inches 342.0M
                                                        :weight 8.80M}
                           "hhmr" #:game-member-results{:event "hhmr"
                                                        :class "womens"
                                                        :score 671.9597M
                                                        :clock-minutes nil
                                                        :distance-inches 694.0M
                                                        :weight 16.00M}}}
             1792 {:members/id 1792
                   :members/first-name "Denice"
                   :members/last-name "Veenstra"
                   :game-results-placing/placing 9
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 792.4528M
                                                        :clock-minutes nil
                                                        :distance-inches 168.0M
                                                        :weight 28.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 767.8899M
                                                         :clock-minutes nil
                                                         :distance-inches 418.5M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 620.0489M
                                                         :clock-minutes nil
                                                         :distance-inches 634.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 826.7068M
                                                         :clock-minutes nil
                                                         :distance-inches 1029.3M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 735.8277M
                                                            :clock-minutes nil
                                                            :distance-inches 324.5M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 685.7143M
                                                         :clock-minutes nil
                                                         :distance-inches 384.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 799.7676M
                                                         :clock-minutes nil
                                                         :distance-inches 826.0M
                                                         :weight 16.00M}}}
             1800 {:members/id 1800
                   :members/first-name "Douglas"
                   :members/last-name "Sparks"
                   :game-results-placing/placing 5
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 0.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 108.0M
                                                        :weight 42.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 0.0000M
                                                         :clock-minutes nil
                                                         :distance-inches 224.5M
                                                         :weight 42.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 330.5936M
                                                         :clock-minutes nil
                                                         :distance-inches 362.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 355.6368M
                                                         :clock-minutes nil
                                                         :distance-inches 632.5M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 403.0418M
                                                            :clock-minutes nil
                                                            :distance-inches 212.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 448.1268M
                                                         :clock-minutes nil
                                                         :distance-inches 311.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 327.9863M
                                                         :clock-minutes nil
                                                         :distance-inches 480.5M
                                                         :weight 22.00M}}}
             1802 {:members/id 1802
                   :members/first-name "Mark"
                   :members/last-name "Smycniuk"
                   :game-results-placing/placing 4
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 0.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 168.0M
                                                        :weight 42.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 0.0000M
                                                         :clock-minutes nil
                                                         :distance-inches 250.0M
                                                         :weight 42.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 332.4201M
                                                         :clock-minutes nil
                                                         :distance-inches 364.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 435.7605M
                                                         :clock-minutes nil
                                                         :distance-inches 775.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 473.3840M
                                                            :clock-minutes nil
                                                            :distance-inches 249.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 445.2450M
                                                         :clock-minutes nil
                                                         :distance-inches 309.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 358.3618M
                                                         :clock-minutes nil
                                                         :distance-inches 525.0M
                                                         :weight 22.00M}}}
             1072 {:members/id 1072
                   :members/first-name "Katie"
                   :members/last-name "Crowley"
                   :game-results-placing/placing 6
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 849.0566M
                                                        :clock-minutes nil
                                                        :distance-inches 180.0M
                                                        :weight 28.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womens"
                                                          :score 553.5320M
                                                          :clock-minutes 750
                                                          :distance-inches 195.0M
                                                          :weight 61.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 886.2385M
                                                         :clock-minutes nil
                                                         :distance-inches 483.0M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 793.1540M
                                                         :clock-minutes nil
                                                         :distance-inches 811.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 889.9598M
                                                         :clock-minutes nil
                                                         :distance-inches 1108.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 839.0023M
                                                            :clock-minutes nil
                                                            :distance-inches 370.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 854.7038M
                                                         :clock-minutes nil
                                                         :distance-inches 481.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 850.1161M
                                                         :clock-minutes nil
                                                         :distance-inches 878.0M
                                                         :weight 16.00M}}}
             1167 {:members/id 1167
                   :members/first-name "Jon"
                   :members/last-name "Clarke"
                   :game-results-placing/placing 4
                   :game-member-results/class "masters"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "masters"
                                                        :score 600.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 144.0M
                                                        :weight 42.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "masters"
                                                         :score 506.1107M
                                                         :clock-minutes nil
                                                         :distance-inches 352.0M
                                                         :weight 42.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "masters"
                                                         :score 464.3902M
                                                         :clock-minutes nil
                                                         :distance-inches 476.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "masters"
                                                         :score 489.4642M
                                                         :clock-minutes nil
                                                         :distance-inches 813.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "masters"
                                                            :score 542.7435M
                                                            :clock-minutes nil
                                                            :distance-inches 273.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "masters"
                                                         :score 599.8308M
                                                         :clock-minutes nil
                                                         :distance-inches 354.5M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "masters"
                                                         :score 475.0184M
                                                         :clock-minutes nil
                                                         :distance-inches 646.5M
                                                         :weight 22.00M}}}
             1307 {:members/id 1307
                   :members/first-name "Caitlin"
                   :members/last-name "Gaffney"
                   :game-results-placing/placing 6
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 622.6415M
                                                        :clock-minutes nil
                                                        :distance-inches 132.0M
                                                        :weight 28.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 267.8899M
                                                         :clock-minutes nil
                                                         :distance-inches 146.0M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 324.6944M
                                                         :clock-minutes nil
                                                         :distance-inches 332.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 518.8755M
                                                         :clock-minutes nil
                                                         :distance-inches 646.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 519.2744M
                                                            :clock-minutes nil
                                                            :distance-inches 229.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 511.4983M
                                                         :clock-minutes nil
                                                         :distance-inches 284.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 455.5577M
                                                         :clock-minutes nil
                                                         :distance-inches 470.5M
                                                         :weight 16.00M}}}
             1801 {:members/id 1801
                   :members/first-name "Li"
                   :members/last-name "Teeter"
                   :game-results-placing/placing 7
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 0.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 120.0M
                                                        :weight 21.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 0.0000M
                                                         :clock-minutes nil
                                                         :distance-inches 309.0M
                                                         :weight 21.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 376.0391M
                                                         :clock-minutes nil
                                                         :distance-inches 384.5M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 457.8313M
                                                         :clock-minutes nil
                                                         :distance-inches 570.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 461.4512M
                                                            :clock-minutes nil
                                                            :distance-inches 203.5M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 483.6237M
                                                         :clock-minutes nil
                                                         :distance-inches 268.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 498.1603M
                                                         :clock-minutes nil
                                                         :distance-inches 514.5M
                                                         :weight 16.00M}}}
             1724 {:members/id 1724
                   :members/first-name "Isaiah"
                   :members/last-name "Ploegman"
                   :game-results-placing/placing 7
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 568.7204M
                                                        :clock-minutes nil
                                                        :distance-inches 120.0M
                                                        :weight 56.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "amateurs"
                                                          :score 524.3314M
                                                          :clock-minutes 630
                                                          :distance-inches 168.0M
                                                          :weight 78.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 360.0713M
                                                         :clock-minutes nil
                                                         :distance-inches 202.0M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 405.4795M
                                                         :clock-minutes nil
                                                         :distance-inches 444.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 500.1406M
                                                         :clock-minutes nil
                                                         :distance-inches 889.5M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 460.0760M
                                                            :clock-minutes nil
                                                            :distance-inches 242.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 466.8588M
                                                         :clock-minutes nil
                                                         :distance-inches 324.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 474.7440M
                                                         :clock-minutes nil
                                                         :distance-inches 695.5M
                                                         :weight 22.00M}}}
             1306 {:members/id 1306
                   :members/first-name "Callum"
                   :members/last-name "Richards"
                   :game-results-placing/placing 4
                   :game-member-results/class "amateurs"
                   :events {"caber" #:game-member-results{:event "caber"
                                                          :class "amateurs"
                                                          :score 554.3314M
                                                          :clock-minutes 690
                                                          :distance-inches 168.0M
                                                          :weight 78.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 405.5258M
                                                         :clock-minutes nil
                                                         :distance-inches 227.5M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 488.5845M
                                                         :clock-minutes nil
                                                         :distance-inches 535.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 509.9803M
                                                         :clock-minutes nil
                                                         :distance-inches 907.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 437.2624M
                                                            :clock-minutes nil
                                                            :distance-inches 230.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 430.8357M
                                                         :clock-minutes nil
                                                         :distance-inches 299.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 491.4676M
                                                         :clock-minutes nil
                                                         :distance-inches 720.0M
                                                         :weight 22.00M}}}
             131 {:members/id 131
                  :members/first-name "Norm"
                  :members/last-name "Little"
                  :game-results-placing/placing 8
                  :game-member-results/class "masters"
                  :events {"wob" #:game-member-results{:event "wob"
                                                       :class "masters"
                                                       :score 500.0000M
                                                       :clock-minutes nil
                                                       :distance-inches 120.0M
                                                       :weight 42.00M}
                           "hwfd" #:game-member-results{:event "hwfd"
                                                        :class "masters"
                                                        :score 446.4414M
                                                        :clock-minutes nil
                                                        :distance-inches 310.5M
                                                        :weight 42.00M}
                           "lwfd" #:game-member-results{:event "lwfd"
                                                        :class "masters"
                                                        :score 423.9024M
                                                        :clock-minutes nil
                                                        :distance-inches 434.5M
                                                        :weight 28.00M}
                           "lhmr" #:game-member-results{:event "lhmr"
                                                        :class "masters"
                                                        :score 491.2703M
                                                        :clock-minutes nil
                                                        :distance-inches 816.0M
                                                        :weight 16.00M}
                           "braemar" #:game-member-results{:event "braemar"
                                                           :class "masters"
                                                           :score 452.2863M
                                                           :clock-minutes nil
                                                           :distance-inches 227.5M
                                                           :weight 26.60M}
                           "open" #:game-member-results{:event "open"
                                                        :class "masters"
                                                        :score 491.1168M
                                                        :clock-minutes nil
                                                        :distance-inches 290.3M
                                                        :weight 17.00M}
                           "hhmr" #:game-member-results{:event "hhmr"
                                                        :class "masters"
                                                        :score 437.1785M
                                                        :clock-minutes nil
                                                        :distance-inches 595.0M
                                                        :weight 22.00M}}}
             1334 {:members/id 1334
                   :members/first-name "Owen"
                   :members/last-name "Ferguson"
                   :game-results-placing/placing 1
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 796.2085M
                                                        :clock-minutes nil
                                                        :distance-inches 168.0M
                                                        :weight 56.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "amateurs"
                                                          :score 700.8430M
                                                          :clock-minutes 690
                                                          :distance-inches 192.0M
                                                          :weight 110.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 685.3832M
                                                         :clock-minutes nil
                                                         :distance-inches 384.5M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 682.6484M
                                                         :clock-minutes nil
                                                         :distance-inches 747.5M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 638.1782M
                                                         :clock-minutes nil
                                                         :distance-inches 1135.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 653.0418M
                                                            :clock-minutes nil
                                                            :distance-inches 343.5M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 629.6830M
                                                         :clock-minutes nil
                                                         :distance-inches 437.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 608.5324M
                                                         :clock-minutes nil
                                                         :distance-inches 891.5M
                                                         :weight 22.00M}}}
             1727 {:members/id 1727
                   :members/first-name "Jenn"
                   :members/last-name "Baddeley"
                   :game-results-placing/placing 8
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 509.4340M
                                                        :clock-minutes nil
                                                        :distance-inches 108.0M
                                                        :weight 28.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 395.4128M
                                                         :clock-minutes nil
                                                         :distance-inches 215.5M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 380.9291M
                                                         :clock-minutes nil
                                                         :distance-inches 389.5M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 493.1727M
                                                         :clock-minutes nil
                                                         :distance-inches 614.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 506.8027M
                                                            :clock-minutes nil
                                                            :distance-inches 223.5M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 394.7735M
                                                         :clock-minutes nil
                                                         :distance-inches 217.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 504.9380M
                                                         :clock-minutes nil
                                                         :distance-inches 521.5M
                                                         :weight 16.00M}}}
             1619 {:members/id 1619
                   :members/first-name "Erin"
                   :members/last-name "Swanson"
                   :game-results-placing/placing 11
                   :game-member-results/class "womens"
                   :events {"hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 688.0734M
                                                         :clock-minutes nil
                                                         :distance-inches 375.0M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 685.0856M
                                                         :clock-minutes nil
                                                         :distance-inches 700.5M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 768.2731M
                                                         :clock-minutes nil
                                                         :distance-inches 956.5M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 691.6100M
                                                            :clock-minutes nil
                                                            :distance-inches 305.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 682.2300M
                                                         :clock-minutes nil
                                                         :distance-inches 382.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 727.1495M
                                                         :clock-minutes nil
                                                         :distance-inches 751.0M
                                                         :weight 16.00M}}}
             1798 {:members/id 1798
                   :members/first-name "Peter"
                   :members/last-name "Gillis"
                   :game-results-placing/placing 6
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 0.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 120.0M
                                                        :weight 42.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 0.0000M
                                                         :clock-minutes nil
                                                         :distance-inches 250.0M
                                                         :weight 42.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 342.9224M
                                                         :clock-minutes nil
                                                         :distance-inches 375.5M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 421.7037M
                                                         :clock-minutes nil
                                                         :distance-inches 750.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 376.4259M
                                                            :clock-minutes nil
                                                            :distance-inches 198.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 390.4899M
                                                         :clock-minutes nil
                                                         :distance-inches 271.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 354.9488M
                                                         :clock-minutes nil
                                                         :distance-inches 520.0M
                                                         :weight 22.00M}}}
             1795 {:members/id 1795
                   :members/first-name "Erica"
                   :members/last-name "Norgren"
                   :game-results-placing/placing 5
                   :game-member-results/class "womensmaster"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womensmaster"
                                                        :score 800.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 168.0M
                                                        :weight 21.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womensmaster"
                                                         :score 634.0509M
                                                         :clock-minutes nil
                                                         :distance-inches 324.0M
                                                         :weight 21.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womensmaster"
                                                         :score 441.0758M
                                                         :clock-minutes nil
                                                         :distance-inches 451.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womensmaster"
                                                         :score 557.6763M
                                                         :clock-minutes nil
                                                         :distance-inches 672.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womensmaster"
                                                            :score 596.3719M
                                                            :clock-minutes nil
                                                            :distance-inches 263.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womensmaster"
                                                         :score 558.8441M
                                                         :clock-minutes nil
                                                         :distance-inches 309.5M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womensmaster"
                                                         :score 482.7251M
                                                         :clock-minutes nil
                                                         :distance-inches 496.0M
                                                         :weight 16.00M}}}
             1572 {:members/id 1572
                   :members/first-name "David"
                   :members/last-name "Myers"
                   :game-results-placing/placing 8
                   :game-member-results/class "amateurs"
                   :events {"caber" #:game-member-results{:event "caber"
                                                          :class "amateurs"
                                                          :score 509.3314M
                                                          :clock-minutes 600
                                                          :distance-inches 168.0M
                                                          :weight 78.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 406.4171M
                                                         :clock-minutes nil
                                                         :distance-inches 228.0M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 406.3927M
                                                         :clock-minutes nil
                                                         :distance-inches 445.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 469.4968M
                                                         :clock-minutes nil
                                                         :distance-inches 835.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 403.0418M
                                                            :clock-minutes nil
                                                            :distance-inches 212.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 384.7262M
                                                         :clock-minutes nil
                                                         :distance-inches 267.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 441.9795M
                                                         :clock-minutes nil
                                                         :distance-inches 647.5M
                                                         :weight 22.00M}}}
             1577 {:members/id 1577
                   :members/first-name "Ali"
                   :members/last-name "Gaul"
                   :game-results-placing/placing 7
                   :game-member-results/class "womensmaster"
                   :events {"hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womensmaster"
                                                         :score 655.5773M
                                                         :clock-minutes nil
                                                         :distance-inches 335.0M
                                                         :weight 21.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womensmaster"
                                                         :score 442.0538M
                                                         :clock-minutes nil
                                                         :distance-inches 452.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womensmaster"
                                                         :score 474.6888M
                                                         :clock-minutes nil
                                                         :distance-inches 572.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womensmaster"
                                                            :score 459.1837M
                                                            :clock-minutes nil
                                                            :distance-inches 202.5M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womensmaster"
                                                         :score 502.8021M
                                                         :clock-minutes nil
                                                         :distance-inches 277.5M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womensmaster"
                                                         :score 474.9392M
                                                         :clock-minutes nil
                                                         :distance-inches 488.0M
                                                         :weight 16.00M}}}
             1655 {:members/id 1655
                   :members/first-name "Shawn"
                   :members/last-name "Kane"
                   :game-results-placing/placing 5
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 682.4645M
                                                        :clock-minutes nil
                                                        :distance-inches 144.0M
                                                        :weight 56.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 497.3262M
                                                         :clock-minutes nil
                                                         :distance-inches 279.0M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 509.5890M
                                                         :clock-minutes nil
                                                         :distance-inches 558.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 592.0720M
                                                         :clock-minutes nil
                                                         :distance-inches 1053.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 513.7833M
                                                            :clock-minutes nil
                                                            :distance-inches 270.3M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 548.2709M
                                                         :clock-minutes nil
                                                         :distance-inches 380.5M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 533.4471M
                                                         :clock-minutes nil
                                                         :distance-inches 781.5M
                                                         :weight 22.00M}}}
             1623 {:members/id 1623
                   :members/first-name "Scott"
                   :members/last-name "Bugden"
                   :game-results-placing/placing 5
                   :game-member-results/class "masters"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "masters"
                                                        :score 600.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 144.0M
                                                        :weight 42.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "masters"
                                                          :score 516.0901M
                                                          :clock-minutes 600
                                                          :distance-inches 186.0M
                                                          :weight 69.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "masters"
                                                         :score 493.8893M
                                                         :clock-minutes nil
                                                         :distance-inches 343.5M
                                                         :weight 42.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "masters"
                                                         :score 461.4634M
                                                         :clock-minutes nil
                                                         :distance-inches 473.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "masters"
                                                         :score 529.1993M
                                                         :clock-minutes nil
                                                         :distance-inches 879.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "masters"
                                                            :score 499.0060M
                                                            :clock-minutes nil
                                                            :distance-inches 251.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "masters"
                                                         :score 541.4552M
                                                         :clock-minutes nil
                                                         :distance-inches 320.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "masters"
                                                         :score 453.7105M
                                                         :clock-minutes nil
                                                         :distance-inches 617.5M
                                                         :weight 22.00M}}}
             1166 {:members/id 1166
                   :members/first-name "Evan"
                   :members/last-name "Bunce"
                   :game-results-placing/placing 2
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 568.7204M
                                                        :clock-minutes nil
                                                        :distance-inches 120.0M
                                                        :weight 56.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "amateurs"
                                                          :score 539.3314M
                                                          :clock-minutes 660
                                                          :distance-inches 168.0M
                                                          :weight 78.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 364.5276M
                                                         :clock-minutes nil
                                                         :distance-inches 204.5M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 468.0365M
                                                         :clock-minutes nil
                                                         :distance-inches 512.5M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 518.4144M
                                                         :clock-minutes nil
                                                         :distance-inches 922.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 499.0494M
                                                            :clock-minutes nil
                                                            :distance-inches 262.5M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 487.0317M
                                                         :clock-minutes nil
                                                         :distance-inches 338.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 483.2765M
                                                         :clock-minutes nil
                                                         :distance-inches 708.0M
                                                         :weight 22.00M}}}
             1574 {:members/id 1574
                   :members/first-name "Jack"
                   :members/last-name "Wenstob"
                   :game-results-placing/placing 3
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 682.4645M
                                                        :clock-minutes nil
                                                        :distance-inches 144.0M
                                                        :weight 56.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "amateurs"
                                                          :score 700.8430M
                                                          :clock-minutes 690
                                                          :distance-inches 192.0M
                                                          :weight 110.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 502.6738M
                                                         :clock-minutes nil
                                                         :distance-inches 282.0M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 580.8219M
                                                         :clock-minutes nil
                                                         :distance-inches 636.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 618.4987M
                                                         :clock-minutes nil
                                                         :distance-inches 1100.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 541.8251M
                                                            :clock-minutes nil
                                                            :distance-inches 285.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 597.2622M
                                                         :clock-minutes nil
                                                         :distance-inches 414.5M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 634.8123M
                                                         :clock-minutes nil
                                                         :distance-inches 930.0M
                                                         :weight 22.00M}}}
             1621 {:members/id 1621
                   :members/first-name "Christie"
                   :members/last-name "Hall"
                   :game-results-placing/placing 8
                   :game-member-results/class "womensmaster"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womensmaster"
                                                        :score 628.5714M
                                                        :clock-minutes nil
                                                        :distance-inches 132.0M
                                                        :weight 21.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womensmaster"
                                                          :score 381.2064M
                                                          :clock-minutes 600
                                                          :distance-inches 168.0M
                                                          :weight 37.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womensmaster"
                                                         :score 653.6204M
                                                         :clock-minutes nil
                                                         :distance-inches 334.0M
                                                         :weight 21.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womensmaster"
                                                         :score 435.2078M
                                                         :clock-minutes nil
                                                         :distance-inches 445.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womensmaster"
                                                         :score 453.9419M
                                                         :clock-minutes nil
                                                         :distance-inches 547.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womensmaster"
                                                            :score 467.1202M
                                                            :clock-minutes nil
                                                            :distance-inches 206.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womensmaster"
                                                         :score 482.6620M
                                                         :clock-minutes nil
                                                         :distance-inches 266.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womensmaster"
                                                         :score 425.7908M
                                                         :clock-minutes nil
                                                         :distance-inches 437.5M
                                                         :weight 16.00M}}}
             1570 {:members/id 1570
                   :members/first-name "Rob"
                   :members/last-name "Carlson"
                   :game-results-placing/placing 7
                   :game-member-results/class "masters"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "masters"
                                                        :score 550.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 132.0M
                                                        :weight 42.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "masters"
                                                         :score 490.2948M
                                                         :clock-minutes nil
                                                         :distance-inches 341.0M
                                                         :weight 42.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "masters"
                                                         :score 447.8049M
                                                         :clock-minutes nil
                                                         :distance-inches 459.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "masters"
                                                         :score 496.9898M
                                                         :clock-minutes nil
                                                         :distance-inches 825.5M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "masters"
                                                            :score 474.1551M
                                                            :clock-minutes nil
                                                            :distance-inches 238.5M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "masters"
                                                         :score 543.5702M
                                                         :clock-minutes nil
                                                         :distance-inches 321.3M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "masters"
                                                         :score 498.1631M
                                                         :clock-minutes nil
                                                         :distance-inches 678.0M
                                                         :weight 22.00M}}}
             1788 {:members/id 1788
                   :members/first-name "Juliet"
                   :members/last-name "Ramsay"
                   :game-results-placing/placing 5
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 792.4528M
                                                        :clock-minutes nil
                                                        :distance-inches 168.0M
                                                        :weight 28.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womens"
                                                          :score 553.5320M
                                                          :clock-minutes 750
                                                          :distance-inches 195.0M
                                                          :weight 61.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 954.1284M
                                                         :clock-minutes nil
                                                         :distance-inches 520.0M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 831.7848M
                                                         :clock-minutes nil
                                                         :distance-inches 850.5M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 956.2249M
                                                         :clock-minutes nil
                                                         :distance-inches 1190.5M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 799.3197M
                                                            :clock-minutes nil
                                                            :distance-inches 352.5M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 843.3798M
                                                         :clock-minutes nil
                                                         :distance-inches 474.5M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 956.6227M
                                                         :clock-minutes nil
                                                         :distance-inches 988.0M
                                                         :weight 16.00M}}}
             1620 {:members/id 1620
                   :members/first-name "Valerie"
                   :members/last-name "Keys"
                   :game-results-placing/placing 7
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 566.0377M
                                                        :clock-minutes nil
                                                        :distance-inches 120.0M
                                                        :weight 28.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 480.7339M
                                                         :clock-minutes nil
                                                         :distance-inches 262.0M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 378.4841M
                                                         :clock-minutes nil
                                                         :distance-inches 387.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 488.7550M
                                                         :clock-minutes nil
                                                         :distance-inches 608.5M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 478.4580M
                                                            :clock-minutes nil
                                                            :distance-inches 211.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 514.1115M
                                                         :clock-minutes nil
                                                         :distance-inches 285.5M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 461.8513M
                                                         :clock-minutes nil
                                                         :distance-inches 477.0M
                                                         :weight 16.00M}}}
             1799 {:members/id 1799
                   :members/first-name "Braonain"
                   :members/last-name "Masterton"
                   :game-results-placing/placing 1
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 0.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 156.0M
                                                        :weight 42.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 0.0000M
                                                         :clock-minutes nil
                                                         :distance-inches 407.0M
                                                         :weight 42.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 611.4155M
                                                         :clock-minutes nil
                                                         :distance-inches 669.5M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 504.3576M
                                                         :clock-minutes nil
                                                         :distance-inches 897.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 543.7262M
                                                            :clock-minutes nil
                                                            :distance-inches 286.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 587.8963M
                                                         :clock-minutes nil
                                                         :distance-inches 408.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 462.4573M
                                                         :clock-minutes nil
                                                         :distance-inches 677.5M
                                                         :weight 22.00M}}}
             1663 {:members/id 1663
                   :members/first-name "David"
                   :members/last-name "Haynes"
                   :game-results-placing/placing 5
                   :game-member-results/class "amateurs"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "amateurs"
                                                        :score 625.5924M
                                                        :clock-minutes nil
                                                        :distance-inches 132.0M
                                                        :weight 56.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "amateurs"
                                                          :score 569.3314M
                                                          :clock-minutes 720
                                                          :distance-inches 168.0M
                                                          :weight 78.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 435.8289M
                                                         :clock-minutes nil
                                                         :distance-inches 244.5M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 357.0776M
                                                         :clock-minutes nil
                                                         :distance-inches 391.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 470.9024M
                                                         :clock-minutes nil
                                                         :distance-inches 837.5M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 468.6312M
                                                            :clock-minutes nil
                                                            :distance-inches 246.5M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 439.4813M
                                                         :clock-minutes nil
                                                         :distance-inches 305.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 466.2116M
                                                         :clock-minutes nil
                                                         :distance-inches 683.0M
                                                         :weight 22.00M}}}
             1789 {:members/id 1789
                   :members/first-name "Kristine"
                   :members/last-name "Rothwell"
                   :game-results-placing/placing 8
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 792.4528M
                                                        :clock-minutes nil
                                                        :distance-inches 168.0M
                                                        :weight 28.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womens"
                                                          :score 508.5320M
                                                          :clock-minutes 120
                                                          :distance-inches 195.0M
                                                          :weight 61.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 966.9725M
                                                         :clock-minutes nil
                                                         :distance-inches 527.0M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 823.4719M
                                                         :clock-minutes nil
                                                         :distance-inches 842.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 792.7711M
                                                         :clock-minutes nil
                                                         :distance-inches 987.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 833.3333M
                                                            :clock-minutes nil
                                                            :distance-inches 367.5M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 812.8920M
                                                         :clock-minutes nil
                                                         :distance-inches 457.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 818.6483M
                                                         :clock-minutes nil
                                                         :distance-inches 845.5M
                                                         :weight 16.00M}}}
             1424 {:members/id 1424
                   :members/first-name "Steve"
                   :members/last-name "Langard"
                   :game-results-placing/placing 12
                   :game-member-results/class "masters"
                   :events {"hwfd" #:game-member-results{:event "hwfd"
                                                         :class "masters"
                                                         :score 358.0158M
                                                         :clock-minutes nil
                                                         :distance-inches 249.0M
                                                         :weight 42.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "masters"
                                                         :score 323.9024M
                                                         :clock-minutes nil
                                                         :distance-inches 332.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "masters"
                                                         :score 399.7592M
                                                         :clock-minutes nil
                                                         :distance-inches 664.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "masters"
                                                            :score 396.6203M
                                                            :clock-minutes nil
                                                            :distance-inches 199.5M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "masters"
                                                         :score 398.4772M
                                                         :clock-minutes nil
                                                         :distance-inches 235.5M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "masters"
                                                         :score 389.4195M
                                                         :clock-minutes nil
                                                         :distance-inches 530.0M
                                                         :weight 22.00M}}}
             1074 {:members/id 1074
                   :members/first-name "Alex"
                   :members/last-name "McAra"
                   :game-results-placing/placing 2
                   :game-member-results/class "open"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "open"
                                                        :score 796.2085M
                                                        :clock-minutes nil
                                                        :distance-inches 168.0M
                                                        :weight 56.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "open"
                                                          :score 760.6105M
                                                          :clock-minutes 720
                                                          :distance-inches 228.0M
                                                          :weight 102.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "open"
                                                         :score 828.8770M
                                                         :clock-minutes nil
                                                         :distance-inches 465.0M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "open"
                                                         :score 820.0913M
                                                         :clock-minutes nil
                                                         :distance-inches 898.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "open"
                                                         :score 859.1510M
                                                         :clock-minutes nil
                                                         :distance-inches 1528.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "open"
                                                            :score 802.2814M
                                                            :clock-minutes nil
                                                            :distance-inches 422.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "open"
                                                         :score 792.5072M
                                                         :clock-minutes nil
                                                         :distance-inches 550.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "open"
                                                         :score 860.7509M
                                                         :clock-minutes nil
                                                         :distance-inches 1261.0M
                                                         :weight 22.00M}}}
             1463 {:members/id 1463
                   :members/first-name "Connie"
                   :members/last-name "Larose"
                   :game-results-placing/placing 4
                   :game-member-results/class "womensmaster"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womensmaster"
                                                        :score 685.7143M
                                                        :clock-minutes nil
                                                        :distance-inches 144.0M
                                                        :weight 21.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womensmaster"
                                                          :score 443.8372M
                                                          :clock-minutes 60
                                                          :distance-inches 180.0M
                                                          :weight 40.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womensmaster"
                                                         :score 647.7495M
                                                         :clock-minutes nil
                                                         :distance-inches 331.0M
                                                         :weight 21.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womensmaster"
                                                         :score 478.2396M
                                                         :clock-minutes nil
                                                         :distance-inches 489.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womensmaster"
                                                         :score 546.8880M
                                                         :clock-minutes nil
                                                         :distance-inches 659.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womensmaster"
                                                            :score 548.7528M
                                                            :clock-minutes nil
                                                            :distance-inches 242.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womensmaster"
                                                         :score 592.1191M
                                                         :clock-minutes nil
                                                         :distance-inches 328.5M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womensmaster"
                                                         :score 477.8589M
                                                         :clock-minutes nil
                                                         :distance-inches 491.0M
                                                         :weight 16.00M}}}
             1723 {:members/id 1723
                   :members/first-name "Dylan"
                   :members/last-name "Kane"
                   :game-results-placing/placing 9
                   :game-member-results/class "amateurs"
                   :events {"hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 379.6791M
                                                         :clock-minutes nil
                                                         :distance-inches 213.0M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 403.6530M
                                                         :clock-minutes nil
                                                         :distance-inches 442.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "amateurs"
                                                         :score 439.6964M
                                                         :clock-minutes nil
                                                         :distance-inches 782.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 437.2624M
                                                            :clock-minutes nil
                                                            :distance-inches 230.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 456.0519M
                                                         :clock-minutes nil
                                                         :distance-inches 316.5M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 416.3823M
                                                         :clock-minutes nil
                                                         :distance-inches 610.0M
                                                         :weight 22.00M}}}
             1726 {:members/id 1726
                   :members/first-name "Jenny"
                   :members/last-name "Arnold"
                   :game-results-placing/placing 3
                   :game-member-results/class "womens"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womens"
                                                        :score 679.2453M
                                                        :clock-minutes nil
                                                        :distance-inches 144.0M
                                                        :weight 28.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womens"
                                                          :score 462.5872M
                                                          :clock-minutes 60
                                                          :distance-inches 180.0M
                                                          :weight 46.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womens"
                                                         :score 612.8440M
                                                         :clock-minutes nil
                                                         :distance-inches 334.0M
                                                         :weight 28.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womens"
                                                         :score 589.2421M
                                                         :clock-minutes nil
                                                         :distance-inches 602.5M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womens"
                                                         :score 690.3614M
                                                         :clock-minutes nil
                                                         :distance-inches 859.5M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womens"
                                                            :score 690.4762M
                                                            :clock-minutes nil
                                                            :distance-inches 304.5M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womens"
                                                         :score 629.0941M
                                                         :clock-minutes nil
                                                         :distance-inches 351.5M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womens"
                                                         :score 681.6421M
                                                         :clock-minutes nil
                                                         :distance-inches 704.0M
                                                         :weight 16.00M}}}
             1031 {:members/id 1031
                   :members/first-name "Damien"
                   :members/last-name "Fisher"
                   :game-results-placing/placing 3
                   :game-member-results/class "open"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "open"
                                                        :score 796.2085M
                                                        :clock-minutes nil
                                                        :distance-inches 168.0M
                                                        :weight 56.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "open"
                                                          :score 730.6105M
                                                          :clock-minutes 660
                                                          :distance-inches 228.0M
                                                          :weight 102.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "open"
                                                         :score 780.7487M
                                                         :clock-minutes nil
                                                         :distance-inches 438.0M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "open"
                                                         :score 783.1050M
                                                         :clock-minutes nil
                                                         :distance-inches 857.5M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "open"
                                                         :score 833.8487M
                                                         :clock-minutes nil
                                                         :distance-inches 1483.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "open"
                                                            :score 735.7414M
                                                            :clock-minutes nil
                                                            :distance-inches 387.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "open"
                                                         :score 757.2046M
                                                         :clock-minutes nil
                                                         :distance-inches 525.5M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "open"
                                                         :score 869.6246M
                                                         :clock-minutes nil
                                                         :distance-inches 1274.0M
                                                         :weight 22.00M}}}
             1615 {:members/id 1615
                   :members/first-name "Amanda"
                   :members/last-name "Farrell Walsh"
                   :game-results-placing/placing 6
                   :game-member-results/class "womensmaster"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womensmaster"
                                                        :score 685.7143M
                                                        :clock-minutes nil
                                                        :distance-inches 144.0M
                                                        :weight 21.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "womensmaster"
                                                          :score 433.7064M
                                                          :clock-minutes 705
                                                          :distance-inches 168.0M
                                                          :weight 37.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womensmaster"
                                                         :score 585.1272M
                                                         :clock-minutes nil
                                                         :distance-inches 299.0M
                                                         :weight 21.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womensmaster"
                                                         :score 405.8680M
                                                         :clock-minutes nil
                                                         :distance-inches 415.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womensmaster"
                                                         :score 556.0166M
                                                         :clock-minutes nil
                                                         :distance-inches 670.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womensmaster"
                                                            :score 448.9796M
                                                            :clock-minutes nil
                                                            :distance-inches 198.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womensmaster"
                                                         :score 470.4028M
                                                         :clock-minutes nil
                                                         :distance-inches 259.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womensmaster"
                                                         :score 519.7080M
                                                         :clock-minutes nil
                                                         :distance-inches 534.0M
                                                         :weight 16.00M}}}
             1568 {:members/id 1568
                   :members/first-name "Joshua"
                   :members/last-name "Del Sol"
                   :game-results-placing/placing 2
                   :game-member-results/class "masters"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "masters"
                                                        :score 600.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 144.0M
                                                        :weight 42.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "masters"
                                                          :score 561.0901M
                                                          :clock-minutes 690
                                                          :distance-inches 186.0M
                                                          :weight 69.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "masters"
                                                         :score 529.8347M
                                                         :clock-minutes nil
                                                         :distance-inches 368.5M
                                                         :weight 42.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "masters"
                                                         :score 511.2195M
                                                         :clock-minutes nil
                                                         :distance-inches 524.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "masters"
                                                         :score 518.0614M
                                                         :clock-minutes nil
                                                         :distance-inches 860.5M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "masters"
                                                            :score 594.4334M
                                                            :clock-minutes nil
                                                            :distance-inches 299.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "masters"
                                                         :score 627.7496M
                                                         :clock-minutes nil
                                                         :distance-inches 371.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "masters"
                                                         :score 562.0867M
                                                         :clock-minutes nil
                                                         :distance-inches 765.0M
                                                         :weight 22.00M}}}
             1465 {:members/id 1465
                   :members/first-name "Estelle"
                   :members/last-name "Matheson"
                   :game-results-placing/placing 9
                   :game-member-results/class "womensmaster"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "womensmaster"
                                                        :score 628.5714M
                                                        :clock-minutes nil
                                                        :distance-inches 132.0M
                                                        :weight 21.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "womensmaster"
                                                         :score 630.1370M
                                                         :clock-minutes nil
                                                         :distance-inches 322.0M
                                                         :weight 21.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "womensmaster"
                                                         :score 399.0220M
                                                         :clock-minutes nil
                                                         :distance-inches 408.0M
                                                         :weight 14.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "womensmaster"
                                                         :score 489.6266M
                                                         :clock-minutes nil
                                                         :distance-inches 590.0M
                                                         :weight 12.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "womensmaster"
                                                            :score 421.7687M
                                                            :clock-minutes nil
                                                            :distance-inches 186.0M
                                                            :weight 13.40M}
                            "open" #:game-member-results{:event "open"
                                                         :class "womensmaster"
                                                         :score 409.1068M
                                                         :clock-minutes nil
                                                         :distance-inches 224.0M
                                                         :weight 8.80M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "womensmaster"
                                                         :score 481.2652M
                                                         :clock-minutes nil
                                                         :distance-inches 494.5M
                                                         :weight 16.00M}}}
             1585 {:members/id 1585
                   :members/first-name "Donovan"
                   :members/last-name "Lewis"
                   :game-results-placing/placing 4
                   :game-member-results/class "amateurs"
                   :events {"hwfd" #:game-member-results{:event "hwfd"
                                                         :class "amateurs"
                                                         :score 596.2567M
                                                         :clock-minutes nil
                                                         :distance-inches 334.5M
                                                         :weight 56.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "amateurs"
                                                         :score 563.0137M
                                                         :clock-minutes nil
                                                         :distance-inches 616.5M
                                                         :weight 28.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "amateurs"
                                                            :score 589.3536M
                                                            :clock-minutes nil
                                                            :distance-inches 310.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "amateurs"
                                                         :score 529.5389M
                                                         :clock-minutes nil
                                                         :distance-inches 367.5M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "amateurs"
                                                         :score 578.4983M
                                                         :clock-minutes nil
                                                         :distance-inches 847.5M
                                                         :weight 22.00M}}}
             1139 {:members/id 1139
                   :members/first-name "Mike"
                   :members/last-name "Baltren"
                   :game-results-placing/placing 1
                   :game-member-results/class "masters"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "masters"
                                                        :score 950.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 228.0M
                                                        :weight 42.00M}
                            "caber" #:game-member-results{:event "caber"
                                                          :class "masters"
                                                          :score 576.0901M
                                                          :clock-minutes 720
                                                          :distance-inches 186.0M
                                                          :weight 69.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "masters"
                                                         :score 776.4198M
                                                         :clock-minutes nil
                                                         :distance-inches 540.0M
                                                         :weight 42.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "masters"
                                                         :score 753.1707M
                                                         :clock-minutes nil
                                                         :distance-inches 772.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "masters"
                                                         :score 761.5894M
                                                         :clock-minutes nil
                                                         :distance-inches 1265.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "masters"
                                                            :score 684.8907M
                                                            :clock-minutes nil
                                                            :distance-inches 344.5M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "masters"
                                                         :score 797.8003M
                                                         :clock-minutes nil
                                                         :distance-inches 471.5M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "masters"
                                                         :score 738.7950M
                                                         :clock-minutes nil
                                                         :distance-inches 1005.5M
                                                         :weight 22.00M}}}
             1535 {:members/id 1535
                   :members/first-name "Shawn"
                   :members/last-name "Trueman"
                   :game-results-placing/placing 10
                   :game-member-results/class "masters"
                   :events {"wob" #:game-member-results{:event "wob"
                                                        :class "masters"
                                                        :score 500.0000M
                                                        :clock-minutes nil
                                                        :distance-inches 120.0M
                                                        :weight 42.00M}
                            "hwfd" #:game-member-results{:event "hwfd"
                                                         :class "masters"
                                                         :score 298.3465M
                                                         :clock-minutes nil
                                                         :distance-inches 207.5M
                                                         :weight 42.00M}
                            "lwfd" #:game-member-results{:event "lwfd"
                                                         :class "masters"
                                                         :score 293.6585M
                                                         :clock-minutes nil
                                                         :distance-inches 301.0M
                                                         :weight 28.00M}
                            "lhmr" #:game-member-results{:event "lhmr"
                                                         :class "masters"
                                                         :score 428.6574M
                                                         :clock-minutes nil
                                                         :distance-inches 712.0M
                                                         :weight 16.00M}
                            "braemar" #:game-member-results{:event "braemar"
                                                            :class "masters"
                                                            :score 405.5666M
                                                            :clock-minutes nil
                                                            :distance-inches 204.0M
                                                            :weight 26.60M}
                            "open" #:game-member-results{:event "open"
                                                         :class "masters"
                                                         :score 438.2403M
                                                         :clock-minutes nil
                                                         :distance-inches 259.0M
                                                         :weight 17.00M}
                            "hhmr" #:game-member-results{:event "hhmr"
                                                         :class "masters"
                                                         :score 407.2373M
                                                         :clock-minutes nil
                                                         :distance-inches 554.3M
                                                         :weight 22.00M}}}}}
  )
