package com.betterddt.mobile.protocol
{
    import flash.events.Event;

    public class LoginEvent extends Event
    {
        public static const LOGIN_DONE:String = "loginDone";
        public var result:LoginResult;

        public function LoginEvent(result:LoginResult)
        {
            super(LOGIN_DONE);
            this.result = result;
        }

        override public function clone():Event
        {
            return new LoginEvent(result);
        }
    }
}
