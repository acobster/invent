(ns invent.ui
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [hiccup2.core :as h]))

(defn render [hiccup]
  (str (h/html hiccup)))

;; --- Item rows ---
;; Per-row signals (qty<id>, name<id>) allow optimistic updates: buttons
;; bump the signal locally, then PATCH; the server response re-renders the
;; canonical state. Signal names must be all-lowercase in attributes
;; (HTML lowercases attribute names; datastar maps kebab-case to camelCase).

(defn- qty-expr [id op]
  (case op
    :inc (format "$qty%d++; @patch('/items/%d/qty')" id id)
    :dec (format "$qty%d = Math.max(0, $qty%d - 1); @patch('/items/%d/qty')" id id id)))

(defn row
  ([item] (row item nil))
  ([{:keys [id name quantity]} error]
   (let [qty-signal (str "qty" id)
         name-signal (str "name" id)]
     [:div.row (cond-> {:id (str "row-" id)
                        "data-signals" (json/write-str {qty-signal quantity
                                                        name-signal name})}
                 error (assoc :class "error"))
      [:input.name (-> {:type "text" :value name
                        "data-on:change" (format "@patch('/items/%d/name')" id)
                        ;; blur commits the value -> change fires -> PATCH
                        "data-on:keydown" "evt.key === 'Enter' && el.blur()"}
                       (assoc (str "data-bind:" name-signal) ""))]
      [:div.qty-controls
       [:button.step {:type "button" :aria-label "decrement"
                      "data-on:click" (qty-expr id :dec)} "−"]
       [:input.qty (-> {:type "number" :min 0 :step 1 :inputmode "numeric"
                        :value quantity
                        "data-on:change" (format "@patch('/items/%d/qty')" id)}
                       (assoc (str "data-bind:" qty-signal) ""))]
       [:button.step {:type "button" :aria-label "increment"
                      "data-on:click" (qty-expr id :inc)} "+"]]
      [:button.delete {:type "button" :aria-label "delete"
                       "data-on:click" (format "@get('/items/%d/delete-confirm')" id)} "×"]
      (when error [:div.row-error error])])))

(defn new-row []
  [:div.row {:id "new-row" "data-signals" "{newName: ''}"}
   ;; the autofocus attribute only applies at page load; data-effect runs
   ;; when the patched-in element initializes, so it focuses on insertion
   [:input.name {:type "text" :placeholder "Item name"
                 "data-bind:new-name" ""
                 "data-effect" "el.focus()"
                 "data-on:blur" "@post('/items')"
                 "data-on:keydown" "evt.key === 'Enter' && el.blur()"}]
   [:div#new-row-error]])

(defn new-row-error [msg]
  [:div#new-row-error [:div.row-error msg]])

(defn items-region
  "The #items element: header, optional blank new-item row, item rows or
   an empty state. Patched wholesale by every mutation endpoint."
  [items {:keys [q flt]} new-row?]
  [:div#items
   [:div.head [:span "ITEM NAME"] [:span "QUANTITY"]]
   (when new-row? (new-row))
   (if (seq items)
     (map row items)
     (when-not new-row?
       [:div.empty
        [:p (if (str/blank? q)
              "no items"
              (str "no items found matching \"" (str/trim q) "\""))]
        (when-not (and (str/blank? q) (str/blank? flt))
          [:button.big {:type "button"
                        "data-on:click" "$q = ''; $flt = ''; @get('/items')"}
           "CLEAR FILTERS"])]))])

;; --- Modal & flash ---

(defn modal-closed [] [:div#modal])

(defn- modal [title & body]
  [:div#modal
   [:div.overlay
    [:div.modal
     [:div.modal-head
      [:span.modal-title title]
      [:button {:type "button" "data-on:click" "@get('/modal/close')"} "CLOSE"]]
     body]]])

(defn copy-modal [items]
  (modal "LIST"
         [:textarea.copy {:readonly true
                          :rows (max 4 (min 16 (count items)))
                          "data-on:click" "el.select()"}
          (str/join "\n" (map :name items))]))

(defn delete-confirm-modal [{:keys [id name]}]
  (modal "DELETE"
         [:p.confirm-text (str "Delete \"" name "\"?")]
         [:div.modal-actions
          [:button {:type "button" "data-on:click" "@get('/modal/close')"} "CANCEL"]
          [:button.danger {:type "button"
                           "data-on:click" (format "@delete('/items/%d')" id)} "DELETE"]]))

(defn flash [msg]
  [:div#flash
   [:div.flash-msg
    [:span msg]
    [:button {:type "button" :aria-label "dismiss"
              "data-on:click" "@get('/flash/close')"} "×"]]])

(defn flash-closed [] [:div#flash])

;; --- Page ---

(defn page [items]
  (str
   (h/html
    (h/raw "<!DOCTYPE html>")
    [:html {:lang "en"}
     [:head
      [:meta {:charset "utf-8"}]
      [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
      [:title "Inventory"]
      [:link {:rel "stylesheet" :href "/css/style.css"}]
      [:script {:type "module" :src "/js/datastar.js"}]]
     ;; Live updates. _rev and _up are server-owned bookkeeping; the leading
     ;; underscore keeps datastar from sending them back on every request.
     ;;   data-init            opens the stream on page load
     ;;   on-signal-patch      re-renders using THIS client's q/flt, and the
     ;;                        filter scopes it to _rev so local optimistic
     ;;                        writes ($qty3++) can't trigger a refetch loop
     ;;   on-interval          reconnect watchdog: each tick spends the token
     ;;                        the 10s heartbeat set, or reopens a dead stream.
     ;;                        Covers the gap after datastar's own retry gives
     ;;                        up (retryMaxCount 10, roughly 3 minutes).
     [:body {"data-signals" "{q: '', flt: '', _rev: 0, _up: false}"
             "data-init" "@get('/events')"
             "data-on-signal-patch" "@get('/items')"
             "data-on-signal-patch-filter" "{include: /^_rev$/}"
             "data-on-interval__duration.20s" "$_up ? ($_up = false) : @get('/events')"}
      (flash-closed)
      [:main (items-region items {} false)]
      [:footer.bar
       [:div.actions
        [:button.big {:type "button" "data-on:click" "@get('/items/new-row')"} "ADD"]
        [:div.spacer]
        [:input.search {:type "search" :placeholder "SEARCH..."
                        "data-bind:q" ""
                        "data-on:input__debounce.300ms" "@get('/items')"}]
        [:button.clear-search {:type "button" :aria-label "clear search"
                               "data-on:click" "$q = ''; @get('/items')"} "×"]]
       [:div.filters
        [:button.filter {:type "button"
                         "data-class:active" "$flt == 'low'"
                         "data-on:click" "$flt = ($flt == 'low' ? '' : 'low'); @get('/items')"}
         "LOW"]
        [:span.sep "|"]
        [:button.filter {:type "button"
                         "data-class:active" "$flt == 'out'"
                         "data-on:click" "$flt = ($flt == 'out' ? '' : 'out'); @get('/items')"}
         "OUT OF STOCK"]
        [:span.sep "|"]
        [:button.filter {:type "button" "data-on:click" "@get('/copy')"} "COPY LIST"]]]
      (modal-closed)]])))
