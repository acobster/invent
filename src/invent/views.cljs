(ns invent.views
  (:require [reagent.core :as reagent]))

(defonce items (reagent/atom []))

(defn get-items []
  (let [conn (dh/get-conn)]
    (reset! items (sort-by second (dh/all-items conn)))))

(defn item-form []
  (let [name (reagent/atom "")
        quantity (reagent/atom "")]
    (fn []
      [:<>
       [:input {:type "text"
                :placeholder "Item name"
                :value @name
                :on-change #(reset! name (-> % .-target .-value))}]
       [:input {:type "number"
                :placeholder "Quantity"
                :value @quantity
                :on-change #(reset! quantity (-> % .-target .-value))}
        ]
       [:button {:on-click #(do
                             (let [conn (dh/get-conn)]
                               (dh/insert-item conn @name (js/parseInt @quantity)))
                             (reset! name "")
                             (reset! quantity "")
                             (get-items))}
        "Add Item"]])))

(defn item-list []
  [:div
   [:h2 "Items"]
   [:button {:on-click get-items} "Refresh"]
   [:table
    [:thead
     [:tr [:th "Name"] [:th "Quantity"]]]
    [:tbody
     (for [[e name qty] @items]
       ^{:key e}
       [:tr [:td name] [:td qty]])]]])

(defn main-view []
  [:div
   [:h1 "Inventory App"]
   [item-form]
   [item-list]])
