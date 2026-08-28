(defproject invent "0.1.0-SNAPSHOT"
  :description "Personal/family inventory tracking app"
  :dependencies [[org.clojure/clojure "1.12.0"]
                 [http-kit "2.8.0"]
                 [hiccup "2.0.0"]
                 [compojure "1.7.1"]
                 [replikativ/konserve-jdbc "0.5.0"]
                 [org.xerial/sqlite-jdbc "3.46.0.0"]
                 [datastar-clojure "0.2.0"]]
  :main invent.core
  :aot :all)
