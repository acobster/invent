(ns invent.utils
  "Utility functions for the inventory app.")

(defn levenshtein-distance [s1 s2]
  (let [len1 (count s1)
        len2 (count s2)
        cache (vec (for [i (range (inc len1))] (vec (for [j (range (inc len2))] 0))))]
    (doseq [i (range len1)]
      (aset (nth cache i) 0 (inc i)))
    (doseq [j (range len2)]
      (aset (nth cache 0) j (inc j)))
    (doall
     (for [i (range 1 (inc len1))]
       (doall
        (for [j (range 1 (inc len2))]
          (let [cost (if (= (nth s1 (dec i)) (nth s2 (dec j))) 0 1)]
            (aset (nth cache i) j
                  (min (inc (nth (nth cache (dec i)) j))
                       (inc (nth (nth cache i) (dec j)))
                       (+ (nth (nth cache (dec i)) (dec j)) cost))))))))
    (nth (nth cache (dec len1)) (dec len2))))

(defn case-insensitive-unique? [items new-name]
  (let [new-lower (.toLowerCase new-name)]
    (not-any? #(= (.toLowerCase %) new-lower)
              (map first items))))

(defn validate-item [name quantity]
  (cond
    (or (empty? name) (nil? name)) {:error "Name is required"}
    (< quantity 0) {:error "Quantity must be non-negative"}
    (> (count name) 255) {:error "Name too long"}
    :else nil))
