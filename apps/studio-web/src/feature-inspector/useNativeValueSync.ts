import { useEffect, useRef } from "react";
import { flushSync } from "react-dom";

/**
 * 文本类输入框(名称/航向角/宽度/限速等数值输入)用 `defaultValue` 而不是 `value`
 * 绑定,并额外挂一个原生事件监听把 DOM 变化同步进组件状态,而不是走"受控 value +
 * onChange"的常规写法。原因是两层 React DOM 行为叠加:
 * 1)React 给受控 input 打了"脏值检查"补丁(inputValueTracking):只有 DOM 的
 *    value 与它内部记录的上一个值不一致,原生 input/change 事件才会被转发成合成
 *    onChange。调用方如果直接 `node.value = x`(会经过这层补丁,内部记录跟着更新)
 *    再手动 dispatch 一个裸 Event,补丁会判定"值没变",合成 onChange 不会触发——
 *    select 元素不吃这套补丁,不受影响,这也是文本框/数值输入框被卡住的原因。
 * 2)`value=` 绑定的受控字段在任何一次重渲染(哪怕是同一表单里另一个字段引起的)都会
 *    被重新赋值为当前 state,如果这个字段自己的变化事件还没来得及触发一次 setState,
 *    它在 DOM 上被直接写入的值就会被这次重渲染覆盖掉。
 * 解决:用 `defaultValue` 只在挂载时设置一次初始值,不再随每次渲染被回写;同时用 ref
 * 挂原生 input/change 监听,不经过合成事件的脏值检查,兼容真实键入、Testing Library
 * 的 fireEvent,以及直接操作 DOM 属性再 dispatch 事件这三种触发路径。
 *
 * 从 WaypointForm.tsx 提取为共享 hook(M1-3B):ChannelForm.tsx 的宽度/限速数值
 * 输入需要同一段 DOM 补丁逻辑,复制粘贴会让两处的坑位说明失去同步维护的意义。
 */
export function useNativeValueSync<T extends HTMLInputElement>(onValue: (raw: string) => void) {
  const ref = useRef<T | null>(null);
  const latestOnValue = useRef(onValue);
  // "latest ref"模式的标准写法:写入挪到 useEffect(不带依赖数组,每次渲染 commit 后
  // 都执行一次),避免在渲染体内直接写 ref(react-hooks/refs 规则禁止的做法),
  // 同时保持"闭包总是拿到最新的 onValue"这个行为不变。
  useEffect(() => {
    latestOnValue.current = onValue;
  });

  useEffect(() => {
    const node = ref.current;
    if (!node) {
      return;
    }
    const handleNativeChange = (event: Event) => {
      // 这个监听是原生 DOM 事件回调,不在 React 自己的合成事件调度里,setState
      // 默认不会同步 flush——如果调用方紧接着(不等下一轮渲染)就去读表单的
      // onSubmit 闭包(比如直接调 button.click()),读到的会是还没应用这次更新的
      // 旧闭包。用 flushSync 强制这次更新在返回前就完成渲染,避免这个时序坑。
      flushSync(() => {
        latestOnValue.current((event.target as T).value);
      });
    };
    node.addEventListener("input", handleNativeChange);
    node.addEventListener("change", handleNativeChange);
    return () => {
      node.removeEventListener("input", handleNativeChange);
      node.removeEventListener("change", handleNativeChange);
    };
  }, []);

  return ref;
}
