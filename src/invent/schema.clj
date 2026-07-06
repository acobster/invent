(ns invent.schema)


(def base
  [{:db/ident :item/name
    :db/doc "Item name"
    :db/valueType :db.type/string
    :db/unique :db.unique/value
    :db/cardinality :db.cardinality/one}
   {:db/ident :item/quantity
    :db/doc "Item quantity"
    :db/valueType :db.type/long
    :db/cardinality :db.cardinality/one}])
