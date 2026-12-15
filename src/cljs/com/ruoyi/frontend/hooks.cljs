(ns com.ruoyi.frontend.hooks
  "Common UI hooks."
  (:require
    [reagent.hooks :as hooks]))


(defn use-search-input
  "IME-safe uncontrolled text input, returns [props get-value reset!].

   Controlled inputs (value + upper-level state) re-render and write back the
   value on every keystroke, which breaks Chinese IME composition (pinyin
   letters hit the screen directly and candidate words cannot be composed).
   Here typing never triggers a re-render; the current value is read only when
   searching/submitting. reset! clears both the internal ref and the DOM value.

   Only suitable for search boxes that do not need per-keystroke reactions;
   inputs with real-time linkage (e.g. cron description) do not apply."
  ([] (use-search-input ""))
  ([initial]
   (let [ref (hooks/use-ref nil)
         val (hooks/use-ref initial)]
     [{:ref ref
       :defaultValue initial
       :on-change (fn [^js e] (set! (.-current val) (.. e -target -value)))}
      (fn [] (.-current val))
      (fn []
        (set! (.-current val) initial)
        (when-let [el (.-current ref)]
          (set! (.-value el) initial)))])))
