(ns com.ruoyi.infra.cron-test
  "Cron 表达式规范化, 合法性校验与 misfire 策略构建."
  (:require
    [clojure.test :refer [deftest is testing]]
    [com.ruoyi.infra.cron :as cron]
    [com.ruoyi.infra.cron :refer [cron-schedule valid?]]))


(defn- trigger
  "用返回的构建器真建一个触发器, 读回表达式与 misfire 指令."
  [expression policy]
  (-> (org.quartz.TriggerBuilder/newTrigger)
      (.withIdentity "t" "g")
      (.withSchedule (cron-schedule expression policy))
      (.build)))


(defn- builder?
  [x]
  (instance? org.quartz.CronScheduleBuilder x))


(deftest valid?-test
  (testing "5 位表达式自动补秒后合法"
    (is (true? (cron/valid? "0 3 * * ?"))))
  (testing "6 位与 7 位 Quartz 表达式合法"
    (is (true? (cron/valid? "0 0 3 * * ?")))
    (is (true? (cron/valid? "0 0 3 * * ? 2026"))))
  (testing "空值与乱码不合法"
    (is (not (cron/valid? nil)))
    (is (not (cron/valid? "")))
    (is (not (cron/valid? "not a cron"))))
  (testing "日位用 * 而不用 ? 时 Quartz 判定非法"
    (is (not (cron/valid? "0 3 * * *")))))


(deftest cron-schedule-test
  (testing "三种 misfire 策略都返回可用的构建器"
    (doseq [policy ["1" "2" "3"]]
      (is (builder? (cron-schedule "0 0 3 * * ?" policy))
          (str "policy " policy))))
  (testing "未知或缺失策略仍返回构建器"
    (is (builder? (cron-schedule "0 0 3 * * ?" nil)))
    (is (builder? (cron-schedule "0 0 3 * * ?" "9"))))
  (testing "5 位表达式会先补秒"
    (is (builder? (cron-schedule "0 3 * * ?" nil))))
  (testing "非法表达式抛出"
    (is (thrown? Exception (cron-schedule "bogus" nil)))))


(deftest misfire-policy-effect-test
  (testing "三种策略在真实触发器上产生不同的 misfire 指令"
    (is (= -1 (.getMisfireInstruction (trigger "0 0 3 * * ?" "1"))))
    (is (= 1 (.getMisfireInstruction (trigger "0 0 3 * * ?" "2"))))
    (is (= 2 (.getMisfireInstruction (trigger "0 0 3 * * ?" "3")))))
  (testing "未知或缺失策略保留默认指令 0"
    (is (= 0 (.getMisfireInstruction (trigger "0 0 3 * * ?" nil))))
    (is (= 0 (.getMisfireInstruction (trigger "0 0 3 * * ?" "9")))))
  (testing "5 位表达式补秒后进入触发器"
    (is (= "0 0 3 * * ?" (.getCronExpression (trigger "0 3 * * ?" nil))))))