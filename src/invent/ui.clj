(ns invent.ui
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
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

(defn items-region
  "The #items element: header and item rows or an empty state. Patched
   wholesale by every mutation endpoint."
  [items {:keys [q flt]}]
  [:div#items
   [:div.head [:span "ITEM NAME"] [:span "QUANTITY"]]
   (if (seq items)
     (map row items)
     [:div.empty
      [:p (if (str/blank? q)
            "no items"
            (str "no items found matching \"" (str/trim q) "\""))]
      (when-not (and (str/blank? q) (str/blank? flt))
        [:button.big {:type "button"
                      "data-on:click" "$q = ''; $flt = ''; @get('/items')"}
         "CLEAR FILTERS"])])])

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

;; --- Live updates ---
;; Two elements on purpose: datastar allows one in-flight fetch per element,
;; so the /items refetch must not share an element with the held-open stream.

(defn updates-stream
  "Opens the /updates SSE stream on page load (data-init; datastar v1 has no
   load event) and keeps reconnecting forever: mid-stream errors use datastar's
   built-in retry/backoff; clean closes (app restart) and exhausted retries
   re-open after a short delay, i.e. polling."
  []
  [:div#updates
   {"data-init" "@get('/updates')"
    "data-on:datastar-fetch"
    (str "evt.detail.el === el"
         " && ['finished', 'retries-failed'].includes(evt.detail.type)"
         " && setTimeout(() => @get('/updates'), 2000)")}])

(defn sync-listener
  "Re-fetches this client's view (with its own q/flt signals) whenever the
   server broadcasts a _sync signal patch; local signal changes don't carry
   _sync so they never trigger a refetch. Also reloads the page when the
   device wakes from sleep, since the stream may have died silently."
  []
  [:div#sync
   {"data-on:datastar-signal-patch" "evt.detail._sync && @get('/items')"
    "data-on:visibilitychange__window"
    "document.visibilityState === 'visible' && window.location.reload()"}])

;; --- Page ---

(defn- css-href
  "Cache-busted stylesheet href: the query string is the file's mtime as a
   unix timestamp, so clients re-fetch when it changes but cache otherwise.
   Works from the filesystem in dev and from the jar entry in prod."
  []
  (let [t (try (-> (io/resource "public/css/style.css")
                   .openConnection
                   .getLastModified)
               (catch Exception _ 0))]
    (str "/css/style.css?" (quot t 1000))))

(defn page [items]
  (str
   (h/html
    (h/raw "<!DOCTYPE html>")
    [:html {:lang "en"}
     [:head
      [:meta {:charset "utf-8"}]
      ;; interactive-widget makes Chrome resize the layout viewport when the
      ;; keyboard opens (Firefox default), keeping the bottom bar above it
      [:meta {:name "viewport" :content "width=device-width, interactive-widget=resizes-content"}]
      [:title "Inventory"]
      [:link {:rel "stylesheet" :href (css-href)}]
      [:script {:type "module" :src "/js/datastar.js"}]]
     ;; cid identifies this page load so a mutation's broadcast can skip the
     ;; window that made it (it renders from its own response instead)
     [:body {"data-signals" (format "{q: '', flt: '', cid: '%s'}" (random-uuid))}
      (updates-stream)
      (sync-listener)
      (flash-closed)
      [:main (items-region items {})]
      [:footer.bar
       ;; a form so Enter in the search box and the ADD button share one
       ;; handler (datastar auto-prevents native form submission); adds
       ;; whatever is in the search box, no-op when it's blank
       [:form.actions {"data-on:submit" "$q.trim() && @post('/items')"}
        [:button.big {:type "submit"} "ADD"]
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
