package com.changyu.ochat;

// Deliberately no command, path or package argument.
interface IBackgroundPowerService {
    int setExempt(boolean enabled, boolean allowRemoval) = 0;
    int setDataSaverExempt(boolean enabled, boolean allowRemoval) = 1;
    void destroy() = 16777114;
}
