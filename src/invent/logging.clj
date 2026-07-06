(ns invent.logging
  "Must be required before invent.db: c3p0 logs its (chatty) bootstrap the
   moment its classes load, so the timbre config has to be in place first.
   datahike bundles slf4j-timbre, routing all slf4j logging into timbre,
   whose default level is :debug."
  (:require [taoensso.timbre :as timbre]))

(timbre/merge-config!
 {:min-level [[#{"com.mchange.*"} :warn]
              [#{"*"} :info]]})
