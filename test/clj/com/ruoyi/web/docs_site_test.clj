(ns com.ruoyi.web.docs-site-test
  (:require
    [clojure.java.io :as io]
    [clojure.string :as str]
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.web.handler :as handler])
  (:import
    (java.io File)
    (java.nio.file Files)
    (java.nio.file.attribute FileAttribute)))


(defn- write-file!
  [^File dir rel content]
  (let [f (io/file dir rel)]
    (io/make-parents f)
    (spit f content)
    f))


(defn- body-str
  [resp]
  (let [b (:body resp)]
    (cond
      (nil? b) nil
      (string? b) b
      (instance? File b) (slurp b)
      :else (str b))))


(deftest wrap-docs-site-test
  (let [base-dir (.toFile (Files/createTempDirectory "hc-pms-docs-test" (make-array FileAttribute 0)))
        docs-dir (io/file base-dir "docs-site")
        fallback (fn [req] {:status 200 :headers {"X-Inner" "yes"} :body (str "INNER:" (:uri req))})]
    (try
      (write-file! base-dir "secret.txt" "TOP_SECRET_VALUE")
      (write-file! docs-dir "index.html" "<h1>Home</h1>")
      (write-file! docs-dir "archive.html" "<h1>Archive</h1>")
      (write-file! docs-dir "posts/demo.html" "<h1>Demo</h1>")
      (write-file! docs-dir "assets/app.js" "console.log(1);")
      (write-file! docs-dir "assets/diag.svg" "<svg></svg>")
      (write-file! docs-dir "404.html" "<h1>Docs 404</h1>")
      (let [app (handler/wrap-docs-site fallback (.getAbsolutePath docs-dir))]
        (testing "redirects /docs to /docs/"
          (let [resp (app {:request-method :get :uri "/docs"})]
            (is (= 302 (:status resp)))
            (is (= "/docs/" (get-in resp [:headers "Location"])))))

        (testing "serves index.html for /docs/ with no-cache"
          (let [resp (app {:request-method :get :uri "/docs/"})]
            (is (= 200 (:status resp)))
            (is (= "text/html; charset=utf-8" (get-in resp [:headers "Content-Type"])))
            (is (= "no-cache" (get-in resp [:headers "Cache-Control"])))
            (is (= "nosniff" (get-in resp [:headers "X-Content-Type-Options"])))
            (is (= "<h1>Home</h1>" (body-str resp)))))

        (testing "supports cleanUrls resolution"
          (let [r1 (app {:request-method :get :uri "/docs/archive"})
                r2 (app {:request-method :get :uri "/docs/posts/demo"})]
            (is (= 200 (:status r1)))
            (is (= "<h1>Archive</h1>" (body-str r1)))
            (is (= 200 (:status r2)))
            (is (= "<h1>Demo</h1>" (body-str r2)))))

        (testing "serves static assets with proper MIME and caching"
          (let [js  (app {:request-method :get :uri "/docs/assets/app.js"})
                svg (app {:request-method :get :uri "/docs/assets/diag.svg"})]
            (is (= 200 (:status js)))
            (is (= "application/javascript; charset=utf-8" (get-in js [:headers "Content-Type"])))
            (is (= "public, max-age=3600" (get-in js [:headers "Cache-Control"])))
            (is (= 200 (:status svg)))
            (is (= "image/svg+xml" (get-in svg [:headers "Content-Type"])))))

        (testing "HEAD returns headers with nil body"
          (let [resp (app {:request-method :head :uri "/docs/"})]
            (is (= 200 (:status resp)))
            (is (nil? (:body resp)))
            (is (= (str (count "<h1>Home</h1>")) (get-in resp [:headers "Content-Length"])))))

        (testing "missing docs path returns 404 page instead of inner SPA"
          (let [resp (app {:request-method :get :uri "/docs/posts/unpublished"})]
            (is (= 404 (:status resp)))
            (is (nil? (get-in resp [:headers "X-Inner"])))
            (is (= "<h1>Docs 404</h1>" (body-str resp)))))

        (testing "rejects path traversal attempts"
          (doseq [uri ["/docs/../secret.txt"
                       "/docs/%2e%2e/secret.txt"
                       "/docs/posts/../../secret.txt"
                       "/docs/..\\secret.txt"]]
            (let [resp (app {:request-method :get :uri uri})
                  body (or (body-str resp) "")]
              (is (#{403 404} (:status resp)) (str "uri=" uri))
              (is (not (str/includes? body "TOP_SECRET_VALUE")) (str "leaked on " uri)))))

        (testing "delegates non-/docs paths to inner handler"
          (let [r1 (app {:request-method :get :uri "/"})
                r2 (app {:request-method :get :uri "/api/health"})]
            (is (= "INNER:/" (:body r1)))
            (is (= "INNER:/api/health" (:body r2)))))

        (testing "no-op when docs dir is nil or nonexistent"
          (let [noop-nil     (handler/wrap-docs-site fallback nil)
                noop-missing (handler/wrap-docs-site fallback (.getAbsolutePath (io/file base-dir "nope")))]
            (is (= "INNER:/docs/" (:body (noop-nil {:request-method :get :uri "/docs/"}))))
            (is (= "INNER:/docs/" (:body (noop-missing {:request-method :get :uri "/docs/"})))))))
      (finally
        (doseq [f (reverse (file-seq base-dir))]
          (.delete f))))))
