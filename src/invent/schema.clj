(ns invent.schema
  "Datahike schema for the inventory app.")

(def items-schema
  [{:db/ident :item/name
    :db/valueType :db.type/string
    :db/cardinality :db.cardinality/one
    :db/unique :db.unique/identity
    :db/doc "Name of the item (case-insensitive uniqueness enforced at app level)"}
   {:db/ident :item/quantity
    :db/valueType :db.type/long
    :db/cardinality :db.cardinality/one
    :db/index true
    :db/doc "Quantity of the item"}]))
