package com.betterddt.mobile.game
{
    import flash.display.DisplayObjectContainer;
    import flash.events.MouseEvent;
    import flash.events.TouchEvent;
    import flash.ui.Multitouch;
    import flash.ui.MultitouchInputMode;

    /**
     * 触屏 → 鼠标事件映射（docs/03/05）：
     *  单指 BEGIN/MOVE/END → MOUSE_DOWN/MOVE/UP
     *  双指点按 → MOUSE_RIGHT_CLICK
     *  键盘注入接口留给 M1 虚拟按键条。
     */
    public class TouchMouseMapper
    {
        private var _target:DisplayObjectContainer;
        private var _touchId:int = -1;
        private var _secondId:int = -1;

        public function TouchMouseMapper(target:DisplayObjectContainer)
        {
            _target = target;
            try
            {
                Multitouch.inputMode = MultitouchInputMode.TOUCH_POINT;
            }
            catch (e:*) {}

            target.stage.addEventListener(TouchEvent.TOUCH_BEGIN, onBegin, true);
            target.stage.addEventListener(TouchEvent.TOUCH_MOVE, onMove, true);
            target.stage.addEventListener(TouchEvent.TOUCH_END, onEnd, true);
        }

        private function onBegin(e:TouchEvent):void
        {
            if (_touchId == -1)
            {
                _touchId = e.touchPointID;
                _target.stage.dispatchEvent(new MouseEvent(MouseEvent.MOUSE_DOWN, true, false, e.stageX, e.stageY));
            }
            else if (_secondId == -1)
            {
                // 双指点按 → 右键
                _secondId = e.touchPointID;
                _target.stage.dispatchEvent(new MouseEvent(MouseEvent.MOUSE_DOWN, true, false, e.stageX, e.stageY, null, false, true));
                _target.stage.dispatchEvent(new MouseEvent(MouseEvent.MOUSE_UP, true, false, e.stageX, e.stageY, null, false, true));
            }
        }

        private function onMove(e:TouchEvent):void
        {
            if (e.touchPointID == _touchId)
            {
                _target.stage.dispatchEvent(new MouseEvent(MouseEvent.MOUSE_MOVE, true, false, e.stageX, e.stageY));
            }
        }

        private function onEnd(e:TouchEvent):void
        {
            if (e.touchPointID == _touchId)
            {
                _touchId = -1;
                _target.stage.dispatchEvent(new MouseEvent(MouseEvent.MOUSE_UP, true, false, e.stageX, e.stageY));
            }
            else if (e.touchPointID == _secondId)
            {
                _secondId = -1;
            }
        }

        /** M1 虚拟按键条用：向游戏层派发 KeyboardEvent */
        public function sendKey(type:String, charCode:uint, keyCode:uint):void
        {
            _target.stage.dispatchEvent(new flash.events.KeyboardEvent(type, true, false, charCode, keyCode));
        }
    }
}
