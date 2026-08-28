(ns invent.views
  "HTML views for the inventory app.")

(require '[hiccup.core :refer [html]]
         '[hiccup.page-helpers :refer [include-css link-to]]
         '[invent.db :as db])

(defn head []
  [:head
   [:meta {:charset "UTF-8"}]
   [:meta {:name "viewport" :content "width=device-width, initial-scale=1.0"}]
   [:title "Inventory App"]
   [:style
    (str
     "* { box-sizing: border-box; margin: 0; padding: 0; }\n"
     "body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif; \n"
     "      background-color: #f5f5f5; color: #333; line-height: 1.6; padding: 20px; }\n"
     ".container { max-width: 800px; margin: 0 auto; background-white; padding: 20px;"
     "            border-radius: 8px; box-shadow: 0 2px 4px rgba(0,0,0,0.1); }\n"
     "h1 { text-align: center; color: #2c3e50; margin-bottom: 20px; }\n"
     ".form-group { margin-bottom: 15px; }\n"
     "label { display: block; margin-bottom: 5px; font-weight: bold; }\n"
     "input[type='text'], input[type='number'] {\n"
     "    width: 100%; padding: 10px; border: 1px solid #ddd;\n"
     "    border-radius: 4px; font-size: 16px; }\n"
     "button { background-color: #3498db; color: white; padding: 12px 24px;\n"
     "         border: none; border-radius: 4px; cursor: pointer; font-size: 16px;\n"
     "         transition: background-color 0.2s; }\n"
     "button:hover { background-color: #2980b9; }\n"
     ".table-container { overflow-x: auto; margin-top: 20px; }\n"
     "table { width: 100%; border-collapse: collapse; background-white;\n"
     "        box-shadow: 0 1px 3px rgba(0,0,0,0.1); }\n"
     "th, td { padding: 12px; text-align: left; border-bottom: 1px solid #ddd; }\n"
     "th { background-color: #3498db; color: white; font-weight: bold; }\n"
     ".delete-btn { background-color: #e74c3c; padding: 6px 12px; font-size: 14px; }\n"
     ".delete-btn:hover { background-color: #c0392b; }\n"
     ".error-msg { color: #e74c3c; margin-top: 5px; }\n"
     ".success-msg { color: #27ae60; margin-bottom: 15px; }\n")]])

(defn item-form [item-name quantity error success]
  [:div.container
   [:h1 "Inventory App"]
   
   (when success
     [:div {:class "success-msg"} success])
   
   (when error
     [:div {:class "error-msg"} error])
   
   [:form {:method "POST" :action "/"}
    [:div.form-group
     [:label {:for "name"} "Item Name"]
     [:input {:type "text" :id "name" :name "name"
              :value (or item-name "") :required true}]]
    
    [:div.form-group
     [:label {:for "quantity"} "Quantity"]
     [:input {:type "number" :id "quantity" :name "quantity"
              :value (or quantity 0) :min 0 :required true}]]
    
    [:button {:type "submit"} (if item-name "Update Item" "Add Item")]]])

(defn items-table [items]
  [:div.table-container
   [:table
    [:thead
     [:tr
      [:th "Item Name"]
      [:th "Quantity"])]
    [:tbody
     (for [[name quantity] items]
       ^{:key name}
       [:tr
        [:td name]
        [:td quantity]])]]])

(defn home-view [items & {:keys [error success item-name quantity]}]
  [:html
   (head)
   [:body
    [:div.container
     [:h1 "Inventory App"]
     
     (when success
       [:div {:class "success-msg"} success])
      
     (when error
       [:div {:class "error-msg"} error])
     
     [:form {:method "POST" :action "/"}
      [:div.form-group
       [:label {:for "name"} "Item Name"]
       [:input {:type "text" :id "name" :name "name"
                :value (or item-name "") :required true}]]
      
      [:div.form-group
       [:label {:for "quantity"} "Quantity"]
       [:input {:type "number" :id "quantity" :name "quantity"
                :value (or quantity 0) :min 0 :required true}]]
      
      [:button {:type "submit"} "Add Item"]]]
    
    (if (seq items)
      [items-table items]
      [:p "No items in inventory yet."])]]])

(defn not-found []
  [:html
   [:head [:title "404 - Not Found"]]
   [:body [:h1 "404 - Page Not Found"]]])
