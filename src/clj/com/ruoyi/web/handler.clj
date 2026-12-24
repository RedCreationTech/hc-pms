(ns com.ruoyi.web.handler
  (:require
    [clojure.java.io :as io]
    [clojure.string :as str]
    [com.ruoyi.web.middleware.core :as middleware]
    [integrant.core :as ig]
    [reitit.ring :as ring]
    [reitit.swagger-ui :as swagger-ui]
    [ring.util.mime-type :as mime]
    [ring.util.response :as response])
  (:import
    (java.net URLDecoder)
    (java.nio.file Files LinkOption Path)))


(def ^:private docs-mime-types
  {".html" "text/html; charset=utf-8"
   ".htm"  "text/html; charset=utf-8"
   ".js"   "application/javascript; charset=utf-8"
   ".mjs"  "application/javascript; charset=utf-8"
   ".css"  "text/css; charset=utf-8"
   ".svg"  "image/svg+xml"
   ".png"  "image/png"
   ".jpg"  "image/jpeg"
   ".jpeg" "image/jpeg"
   ".webp" "image/webp"
   ".gif"  "image/gif"
   ".json" "application/json; charset=utf-8"
   ".woff2" "font/woff2"
   ".woff" "font/woff"
   ".ico"  "image/x-icon"
   ".pdf"  "application/pdf"})


(defn- docs-content-type
  [^Path file-path]
  (let [name-str (str/lower-case (str (.getFileName file-path)))
        dot-idx  (.lastIndexOf name-str ".")
        ext      (when (nat-int? dot-idx) (subs name-str dot-idx))]
    (or (get docs-mime-types ext)
        (mime/ext-mime-type name-str)
        "application/octet-stream")))


(defn- safe-regular-file
  [^Path root-path ^Path candidate]
  (try
    (let [norm (.normalize candidate)]
      (when (and (.startsWith norm root-path)
                 (Files/isRegularFile norm (make-array LinkOption 0)))
        (let [real (.toRealPath norm (make-array LinkOption 0))]
          (when (.startsWith real root-path)
            real))))
    (catch Exception _ nil)))


(defn- resolve-docs-file
  [^Path root-path ^String rel]
  (let [candidate (.normalize (.resolve root-path rel))]
    (when (.startsWith candidate root-path)
      (if (or (str/blank? rel) (str/ends-with? rel "/"))
        (safe-regular-file root-path (.resolve candidate "index.html"))
        (or (safe-regular-file root-path candidate)
            (safe-regular-file root-path (.resolve root-path (str rel ".html")))
            (safe-regular-file root-path (.resolve candidate "index.html")))))))


(defn- docs-file-response
  [request ^Path file-path status cache-control]
  (let [f            (.toFile file-path)
        size         (.length f)
        content-type (docs-content-type file-path)
        headers      {"Content-Type"           content-type
                      "Content-Length"         (str size)
                      "Cache-Control"          cache-control
                      "X-Content-Type-Options" "nosniff"}]
    {:status  status
     :headers headers
     :body    (when (not= :head (:request-method request)) f)}))


(defn wrap-docs-site
  "当配置了 DOCS_SITE_DIR 且目录存在时, 将 /docs 及 /docs/* 映射为磁盘静态站点(支持 cleanUrls),
   绕过 SPA fallback / JWT / operlog, 便于文档站点独立秒级热更新."
  ([handler]
   (wrap-docs-site handler (System/getenv "DOCS_SITE_DIR")))
  ([handler docs-dir]
   (let [root-dir (when (and (string? docs-dir) (not (str/blank? docs-dir)))
                    (io/file docs-dir))]
     (if-not (and root-dir (.isDirectory root-dir))
       handler
       (let [root-path (.toRealPath (.toPath root-dir) (make-array LinkOption 0))]
         (fn [request]
           (let [uri    (or (:uri request) "")
                 method (:request-method request)]
             (cond
               (and (#{:get :head} method) (= uri "/docs"))
               (response/redirect "/docs/")

               (and (#{:get :head} method) (str/starts-with? uri "/docs/"))
               (let [raw-rel (subs uri (count "/docs/"))
                     decoded (try
                               (URLDecoder/decode (str/replace raw-rel "+" "%2B") "UTF-8")
                               (catch Exception _ nil))]
                 (if (or (nil? decoded)
                         (str/includes? decoded "\u0000")
                         (str/includes? decoded "\\"))
                   {:status  403
                    :headers {"Content-Type" "text/plain; charset=utf-8"}
                    :body    (when (not= :head method) "Forbidden")}
                   (let [normalized-rel (str/replace decoded #"^/+" "")
                         candidate      (.normalize (.resolve root-path normalized-rel))]
                     (if-not (.startsWith candidate root-path)
                       {:status  403
                        :headers {"Content-Type" "text/plain; charset=utf-8"}
                        :body    (when (not= :head method) "Forbidden")}
                       (if-let [target (resolve-docs-file root-path normalized-rel)]
                         (let [ct            (docs-content-type target)
                               cache-control (if (and (str/starts-with? uri "/docs/assets/")
                                                      (not (str/starts-with? ct "text/html")))
                                               "public, max-age=3600"
                                               "no-cache")]
                           (docs-file-response request target 200 cache-control))
                         (if-let [not-found (safe-regular-file root-path (.resolve root-path "404.html"))]
                           (docs-file-response request not-found 404 "no-cache")
                           {:status  404
                            :headers {"Content-Type" "text/plain; charset=utf-8"}
                            :body    (when (not= :head method) "Not found")}))))))

               :else
               (handler request)))))))))


(defn- spa-not-found-handler
  "SPA fallback: 非 API 路径一律返回 index.html,让前端路由处理."
  [request]
  (if (and (string? (:uri request))
           (not (str/starts-with? (:uri request) "/api/")))
    (-> (response/resource-response "public/index.html")
        (response/content-type "text/html; charset=utf-8"))
    (-> {:status 404 :body "Not found"}
        (response/content-type "text/plain"))))


(defonce ^:private ring-handler-atom (atom nil))


(defn- wrap-no-cache-static
  "非 API 的 GET 响应统一加 Cache-Control: no-cache.
   静态资源响应没有显式缓存指令时浏览器会做启发式缓存,shadow-cljs watch
   重启后可能继续用旧的 app.js,触发 Stale Output 警告.no-cache 强制浏览器
   每次重新校验(未变化时返回 304,开销很小)."
  [handler]
  (fn [request]
    (let [resp (handler request)]
      (if (and (some? resp)
               (= :get (:request-method request))
               (not (str/starts-with? (or (:uri request) "") "/api/")))
        (response/header resp "Cache-Control" "no-cache")
        resp))))


(defn ring-handler
  "动态 Ring handler 入口.追踪功能可以通过更新 atom 来切换实际处理函数."
  [request]
  (@ring-handler-atom request))


(defn set-ring-handler!
  "供调用追踪模块动态替换实际 handler."
  [f]
  (reset! ring-handler-atom f))


(defn current-ring-handler
  "返回当前实际的 Ring handler(不是动态入口)."
  []
  @ring-handler-atom)


(defmethod ig/init-key :handler/ring
  [_ {:keys [router api-path] :as opts}]
  (let [actual (ring/ring-handler
                 (router)
                 (ring/routes
                   ;; Handle trailing slash in routes - add it + redirect to it
                   ;; https://github.com/metosin/reitit/blob/master/doc/ring/slash_handler.md
                   (ring/redirect-trailing-slash-handler)
                   (ring/create-resource-handler {:path "/"})
                   (when (some? api-path)
                     (swagger-ui/create-swagger-ui-handler {:path api-path
                                                            :url  (str api-path "/swagger.json")}))
                   ;; SPA fallback: 所有非 API 404 返回 index.html
                   (ring/create-default-handler
                     {:not-found spa-not-found-handler
                      :method-not-allowed
                      (constantly (-> {:status 405, :body "Not allowed"}
                                      (response/content-type "text/plain")))
                      :not-acceptable
                      (constantly (-> {:status 406, :body "Not acceptable"}
                                      (response/content-type "text/plain")))}))
                 {:middleware [(middleware/wrap-base opts)]})
        actual (wrap-no-cache-static actual)
        actual (wrap-docs-site actual)]
    (reset! ring-handler-atom actual)
    ring-handler))


(defmethod ig/init-key :router/routes
  [_ {:keys [routes]}]
  (mapv (fn [route]
          (if (fn? route)
            (route)
            route))
        routes))


(defmethod ig/init-key :router/core
  [_ {:keys [routes env] :as opts}]
  (if (= env :dev)
    #(ring/router ["" opts routes] {:reitit.router/sequential true :conflicts nil})
    (constantly (ring/router ["" opts routes] {:reitit.router/sequential true :conflicts nil}))))
