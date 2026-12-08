package com.liyu.ime.smart

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import com.liyu.data.prefs.AppPrefs
import com.liyu.data.prefs.SmartSettingsFacade
import com.liyu.data.theme.ColorManager
import com.liyu.data.theme.ThemeManager
import com.liyu.core.data.DataManager
import com.liyu.ime.R
import com.liyu.ime.candidates.popup.PopupCandidatesLayout
import com.liyu.ime.candidates.popup.PopupCandidatesMode
import com.liyu.ime.composition.PopupPosition
import com.liyu.ui.main.MainActivity
import com.liyu.ui.main.NavigationRoute
import com.liyu.ui.settingskit.GlassDialog
import com.liyu.ui.settingskit.Palette
import com.liyu.ui.settingskit.SettingsBuilder
import com.liyu.ui.settingskit.SettingsPalette
import com.liyu.ui.settingskit.SettingsTopBar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Full-screen settings matching the reference flow; editing always belongs to this Activity. */
class SmartSettingsActivity : Activity() {
    private lateinit var prefs: SmartInputPrefs
    private val extra by lazy { getSharedPreferences("smart_input",MODE_PRIVATE) }
    private lateinit var root: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var builder:SettingsBuilder
    private lateinit var facade:SmartSettingsFacade
    private var page="home"
    private val pageBackStack=java.util.ArrayDeque<String>()
    private var renderedPage="home"
    private var pageScrollView:ScrollView?=null
    private val pageScrollPositions=mutableMapOf<String,Int>()
    /**
     * 本页预览共用的偏好快照。
     *
     * 预览不能各自在绘制时直接读偏好：同一个开关影响两张预览时，只有被点的那张会重画，
     * 另一张仍按旧值画（「关掉按键角标，旁边的示意图还留着角标」就是这么来的）。所以页面
     * `render()` 时统一取一次快照，开关回调里 [refreshPreviews] 换一次，所有预览一起换。
     */
    private var previewState=SmartKeyboardPreview.State.fromPrefs()
    /** 本页存活的所有键盘预览；页面重建时清空，随旧视图一起丢弃。 */
    private val previewViews=mutableListOf<SmartKeyboardPreview>()
    private var wheelTab=0
    private var gestureUp=false
    private var keyPreviewLayout="qwerty"
    private var bindingPreview:SmartKeyboardPreview?=null
    private var modelLabelView:TextView?=null
    private var heightExpanded=false
    /** 模糊拼音页读到的引擎状态；null 表示还没读到。 */
    private var fuzzyState:FuzzyPinyinIntegration.State?=null
    /** 读取或部署进行中：八对开关此时不可用，避免连点叠加事务。 */
    private var fuzzyWorking=false
    /** 模糊拼音页顶部的一句状态（读取中 / 部署中 / 失败原因）。 */
    private var fuzzyStatus:String?=null
    /** 是否已经发起过读取：页面重建不再重复问引擎。 */
    private var fuzzyLoaded=false
    private val activityScope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var dark=false
    private val palette get():Palette=builder.palette
    private val ink get()=palette.ink
    private val muted get()=palette.muted
    private val backgroundColor get()=palette.background
    private val groupColor get()=palette.group
    private val selectedColor get()=palette.selected
    private val trackColor get()=palette.track
    private fun dp(v:Int)=SettingsPalette.dp(this,v)
    private fun rounded(color:Int,radius:Int=SettingsPalette.RADIUS_GROUP)=GradientDrawable().apply{setColor(color);cornerRadius=dp(radius).toFloat()}
    /** White (dark: #2C2C2E) capsule with a hairline border, as in the reference top bar. */
    private fun text(value:String,size:Float=18f,color:Int=ink)=TextView(this).apply{text=value;textSize=size;setTextColor(color);gravity=Gravity.CENTER_VERTICAL}
    override fun onCreate(state:Bundle?){
        setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(state)
        prefs=SmartInputPrefs(this)
        facade=SmartSettingsFacade.fromDefault(this)
        page=state?.getString("page")?:intent.getStringExtra("page")?:"home"
        state?.getStringArrayList("pageBackStack")?.forEach{pageBackStack.addLast(it)}
        wheelTab=state?.getInt("wheelTab")?:0
        gestureUp=state?.getBoolean("gestureUp")?:false
        keyPreviewLayout=state?.getString("keyPreviewLayout")?:prefs.layout
        heightExpanded=state?.getBoolean("heightExpanded")?:false
        state?.getBundle("pageScrollPositions")?.let{saved->saved.keySet().forEach{key->pageScrollPositions[key]=saved.getInt(key)}}
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        render()
    }
    override fun onSaveInstanceState(out:Bundle){savePageScroll();super.onSaveInstanceState(out);out.putString("page",page);out.putStringArrayList("pageBackStack",ArrayList(pageBackStack));out.putInt("wheelTab",wheelTab);out.putBoolean("gestureUp",gestureUp);out.putString("keyPreviewLayout",keyPreviewLayout);out.putBoolean("heightExpanded",heightExpanded);out.putBundle("pageScrollPositions",Bundle().apply{pageScrollPositions.forEach{(key,value)->putInt(key,value)}})}
    override fun onDestroy(){activityScope.cancel();super.onDestroy()}
    override fun onResume(){
        super.onResume()
        if(::prefs.isInitialized){
            render()
            activityScope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { ModelManagerStore(DataManager.userDataDir) { a,b -> android.system.Os.rename(a.absolutePath,b.absolutePath) }.identify() }
                }
                if(!isDestroyed)modelLabelView?.text=ModelManagerStore.currentLabel(DataManager.userDataDir)
            }
        }
    }
    override fun onPause(){
        savePageScroll()
        // 退到后台立刻停掉预览动画；回合前台时 render() 会重建页面并重新开始。
        if(::builder.isInitialized)builder.stopMotionPreviews()
        super.onPause()
    }
    @Suppress("DEPRECATION")
    override fun onBackPressed(){if(pageBackStack.isEmpty())finish() else {val next=pageBackStack.removeLast();resetFuzzyIfLeaving(next);page=next;render()}}
    private fun open(next:String){if(next==page)return;resetFuzzyIfLeaving(next);pageBackStack.addLast(page);page=next;render()}
    /**
     * 离开模糊拼音页时丢掉读到的引擎状态：下次进入重新问引擎。
     *
     * 读到的方案 id 与当前方案不一致时 [FuzzyPinyinIntegration.apply] 会拒绝写入，所以
     * 中途切换过方案的会话不能沿用旧状态。
     */
    private fun resetFuzzyIfLeaving(next:String){
        if(page=="fuzzy" && next!="fuzzy"){fuzzyLoaded=false;fuzzyState=null;fuzzyStatus=null}
    }
    private fun savePageScroll(){pageScrollView?.takeIf{it.parent!=null}?.let{pageScrollPositions[renderedPage]=it.scrollY}}
    // Light/dark has one authoritative source: AppPrefs.Advanced.uiMode, reached through the
    // facade. The old smart_input.reference_settings_theme copy is no longer read or written.
    private fun selectedUiMode():AppPrefs.Advanced.UiMode=facade.uiMode()
    private fun setUiMode(mode:AppPrefs.Advanced.UiMode){
        facade.setUiMode(mode)
        AppCompatDelegate.setDefaultNightMode(when(mode){AppPrefs.Advanced.UiMode.DARK->AppCompatDelegate.MODE_NIGHT_YES;AppPrefs.Advanced.UiMode.LIGHT->AppCompatDelegate.MODE_NIGHT_NO;else->AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM})
        // 主题模式的三种取值与配色链接的三种取值是同一套顺序（跟随系统/浅色/深色）。
        applyKeyboardAppearance(currentUiModeIndex())
    }
    private fun resolvedDark(mode:AppPrefs.Advanced.UiMode):Boolean=when(mode){AppPrefs.Advanced.UiMode.DARK->true;AppPrefs.Advanced.UiMode.LIGHT->false;else->resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK==Configuration.UI_MODE_NIGHT_YES}
    @Suppress("DEPRECATION")
    private fun render(){
        savePageScroll()
        dark=resolvedDark(selectedUiMode())
        // The palette/ink/muted/... getters all read builder.palette, so the builder must exist
        // before any of them is touched. Initialising it after the status-bar colours used to
        // crash on launch with "lateinit property builder has not been initialized".
        builder=SettingsBuilder(this,dark);body=builder.body
        // 预览快照与注册表按页重建：旧视图随 root.removeAllViews() 一起丢掉。
        previewViews.clear()
        previewState=SmartKeyboardPreview.State.fromPrefs()
        window.statusBarColor=backgroundColor;window.navigationBarColor=backgroundColor
        window.decorView.systemUiVisibility=if(!dark && Build.VERSION.SDK_INT>=26) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        if (!::root.isInitialized) {
            root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(backgroundColor);fitsSystemWindows=true}
            setContentView(root)
        } else {
            // 已经是本页的窗口内容视图：只换里面的内容，不再 setContentView。
            // 每次 setContentView 都会让系统重新挂一次窗口内容并整屏重绘，开关一按就闪；
            // 复用同一个根视图后，点按只看到目标行/预览变化。
            root.removeAllViews()
            root.setBackgroundColor(backgroundColor)
        }
        val heading=when(page){"display"->"显示";"keys"->"按键";"wheel"->"空格轮盘";"input"->"输入";"layout"->"键盘布局";"fuzzy"->"模糊拼音";else->"键盘设置"}
        val reset = if (page == "wheel") text("↶", 27f).apply {
            gravity = Gravity.CENTER
            minimumWidth = dp(42)
            background = rounded(trackColor, 22)
            contentDescription = "恢复默认轮盘"
            setOnClickListener {
                prefs.wheelSlots = RadialMenuGeometry.DEFAULT_SLOTS
                prefs.wheelStyle = "rainbow"
                render()
            }
        } else null
        root.addView(SettingsTopBar.create(this, heading, builder.palette, { onBackPressed() }, reset), LinearLayout.LayoutParams(-1, dp(58)))
        val scroll=ScrollView(this).apply{isFillViewport=true;clipToPadding=false;isVerticalScrollBarEnabled=false;isHorizontalScrollBarEnabled=false;setPadding(dp(16),dp(7),dp(16),dp(24))}
        scroll.addView(body);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        when(page){"display"->displayPage();"keys"->keysPage();"wheel"->wheelPage();"input"->inputPage();"layout"->layoutPage();"fuzzy"->fuzzyPage();else->homePage()}
        pageScrollView=scroll;renderedPage=page
        val position=pageScrollPositions[page]?:0
        // 先同步滚到位，布局完成后再校正一次：重建后不会先跳回顶部再滑下来。
        scroll.scrollTo(0,position)
        scroll.post{if(pageScrollView===scroll && scroll.parent!=null)scroll.scrollTo(0,position)}
    }
    private fun space(h:Int=16){builder.space(h)}
    private fun section(title:String){builder.section(title)}
    private fun group():LinearLayout=builder.group()
    private fun row(group:LinearLayout?,title:String,value:String="",action:(()->Unit)?=null):LinearLayout=builder.row(group,title,value,onClick=action)
    private fun toggle(group:LinearLayout?,title:String,value:Boolean,summary:String?=null,action:(Boolean)->Unit){builder.toggle(group,title,value,summary=summary,action=action)}
    private fun preview(touch:((String)->Unit)?=null,up:Boolean?=null):SmartKeyboardPreview{
        val p=SmartKeyboardPreview(this).apply{dark=this@SmartSettingsActivity.dark;onKey=touch;gestureUp=up}
        p.keyboardBodyHeight=keyboardHeight();body.addView(p,LinearLayout.LayoutParams(-1,-2));return trackPreview(p)
    }
    /**
     * 动效卡片里的预览：固定高度、强制全键盘键位，效果交给
     * [SmartKeyboardPreview.setMotion] 循环播放。
     *
     * 预览只读偏好、不写偏好；开关在 [builder] 的回调里落盘，页面重建后新预览从第一帧
     * 重新开始，旧预览随视图销毁停表。
     */
    private fun motionPreview(
        demo:SmartKeyboardPreview.MotionDemo,
        enabled:Boolean,
        description:String,
        showFooter:Boolean=false,
    ):SmartKeyboardPreview{
        val view=SmartKeyboardPreview(this).apply{
            dark=this@SmartSettingsActivity.dark
            isClickable=false
            isFocusable=false
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            // 候选条由循环演示接管，用来写「开 / 关」分别是什么效果。
            showCandidates=true
            showBottomBar=showFooter
            showGestureHints=false
            // 强制全键盘：九宫格下也能认出回车、⌫ 和滑行轨迹。
            layoutOverride="qwerty"
            keyboardBodyHeight=ReferenceQwertyGeometry.DEFAULT_BODY_HEIGHT
            contentDescription=description
        }
        view.setMotion(demo,enabled)
        return trackPreview(view)
    }
    /** 悬浮面板不透明度预览：一页背景 + 按当前透明度叠上去的键盘，不播放动画。 */
    private fun floatingAlphaPreview(percent:Int):SmartKeyboardPreview = trackPreview(
        SmartKeyboardPreview(this).apply{
            dark=this@SmartSettingsActivity.dark
            isClickable=false
            isFocusable=false
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            showCandidates=false
            showBottomBar=false
            showGestureHints=false
            layoutOverride="qwerty"
            keyboardBodyHeight=ReferenceQwertyGeometry.DEFAULT_BODY_HEIGHT
            panelAlphaPercent=percent
            contentDescription="悬浮面板不透明度预览"
        }
    )
    private fun keyboardHeight():Int=SmartInputPrefs(this).referenceKeyboardHeight
    private fun homePage(){
        section("布局与显示")
        val layout=group()
        row(layout,"键盘布局",if(prefs.layout=="t9")"九宫格" else "全键盘"){open("layout")}
        row(layout,"九宫格设置","高度、侧栏与功能键"){startActivity(Intent(this,T9SettingsActivity::class.java))}
        row(layout,"显示","字号、键盘高度与外观"){open("display")}
        space();section("输入与手势")
        val input=group()
        row(input,"输入","纠错与表情候选"){open("input")}
        row(input,"按键","拨动符号与功能"){open("keys")}
        row(input,"空格轮盘","快捷功能与外观"){open("wheel")}
        space();val more=group()
        row(more,"更多设置","候选、备份与隐私"){openMoreSettings()}
    }
    /** Uses the same More destination as the launcher, including when opened from the IME. */
    private fun openMoreSettings(){
        startActivity(Intent(this,MainActivity::class.java).apply{
            action=Intent.ACTION_RUN
            putExtra(MainActivity.EXTRA_SETTINGS_ROUTE,NavigationRoute.More as android.os.Parcelable)
        })
    }
    private fun showInputTrial(){
        val dialog=Dialog(this).apply{requestWindowFeature(Window.FEATURE_NO_TITLE);setCanceledOnTouchOutside(true)}
        val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(12),dp(18),dp(16));background=rounded(groupColor,24)}
        panel.addView(text("试用输入",19f).apply{typeface=Typeface.DEFAULT_BOLD},LinearLayout.LayoutParams(-1,dp(42)))
        val editor=EditText(this).apply{hint="在这里试用输入法";textSize=19f;setTextColor(ink);setHintTextColor(muted);setPadding(dp(12),dp(10),dp(12),dp(10));background=rounded(trackColor,12);gravity=Gravity.TOP;minLines=3;inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE;contentDescription="试用输入框"}
        panel.addView(editor,LinearLayout.LayoutParams(-1,dp(118)))
        panel.addView(text("完成",18f,0xff178ed0.toInt()).apply{gravity=Gravity.CENTER;setOnClickListener{dialog.dismiss()}},LinearLayout.LayoutParams(-1,dp(48)))
        dialog.setContentView(panel);dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.setOnDismissListener{editor.text.clear()}
        dialog.show();dialog.window?.setLayout(resources.displayMetrics.widthPixels-dp(40),-2);editor.requestFocus()
        editor.post{if(dialog.isShowing)(getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(editor,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)}
    }
    private fun homeCard(id:String,title:String,subtitle:String,tint:Int,action:()->Unit){
        val card=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(15),dp(16),dp(14));background=rounded(groupColor,23);setOnClickListener{action()};contentDescription="$title，$subtitle"}
        val icon=object:View(this){
            private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas:Canvas){
                val scale=width/40f;canvas.save();canvas.scale(scale,scale)
                pen.color=(tint and 0x00ffffff) or if(dark)0x33000000 else 0x18000000
                canvas.drawRoundRect(RectF(0f,0f,40f,40f),10f,10f,pen)
                pen.color=tint;pen.strokeWidth=1.8f;pen.strokeCap=Paint.Cap.ROUND;pen.strokeJoin=Paint.Join.ROUND
                when(id){
                    "input"->{pen.textSize=22f;pen.typeface=Typeface.DEFAULT;canvas.drawText("字",7f,28f,pen);pen.style=Paint.Style.STROKE;canvas.drawLine(31f,9f,31f,31f,pen);canvas.drawLine(28f,9f,34f,9f,pen);canvas.drawLine(28f,31f,34f,31f,pen)}
                    "display"->{pen.textSize=18f;pen.typeface=Typeface.DEFAULT_BOLD;canvas.drawText("大",4f,27f,pen);pen.textSize=13f;canvas.drawText("小",23f,27f,pen)}
                    "layout"->{pen.style=Paint.Style.STROKE;canvas.drawRoundRect(RectF(7f,11f,33f,29f),3f,3f,pen);pen.style=Paint.Style.FILL;for(r in 0..1)for(c in 0..5)canvas.drawRect(10f+c*3.6f,15f+r*4f,11.7f+c*3.6f,16.7f+r*4f,pen);canvas.drawRoundRect(RectF(13f,24f,27f,26f),1f,1f,pen)}
                    "keys"->{pen.style=Paint.Style.STROKE;val finger=Path().apply{moveTo(17f,31f);lineTo(11f,22f);quadTo(9f,18f,13f,19f);lineTo(17f,23f);lineTo(15f,11f);quadTo(15f,7f,18f,9f);lineTo(21f,20f);quadTo(26f,15f,29f,22f);lineTo(31f,29f);quadTo(27f,36f,20f,33f);close()};canvas.drawPath(finger,pen);canvas.drawArc(RectF(8f,4f,25f,22f),170f,180f,false,pen)}
                    "feedback"->{pen.style=Paint.Style.STROKE;val speaker=Path().apply{moveTo(7f,16f);lineTo(13f,16f);lineTo(21f,9f);lineTo(21f,31f);lineTo(13f,24f);lineTo(7f,24f);close()};canvas.drawPath(speaker,pen);canvas.drawArc(RectF(19f,12f,31f,28f),-65f,130f,false,pen);canvas.drawArc(RectF(19f,7f,37f,33f),-65f,130f,false,pen)}
                    "dictionary"->{pen.style=Paint.Style.STROKE;canvas.drawRoundRect(RectF(9f,7f,31f,33f),3f,3f,pen);canvas.drawLine(14f,7f,14f,33f,pen);canvas.drawLine(19f,15f,27f,15f,pen);canvas.drawLine(19f,21f,27f,21f,pen)}
                    "advanced"->{pen.style=Paint.Style.STROKE;canvas.drawCircle(20f,19f,7f,pen);for(i in 0..7){val angle=Math.toRadians(i*45.0);val cx=cos(angle).toFloat();val cy=sin(angle).toFloat();canvas.drawLine(20f+cx*9f,19f+cy*9f,20f+cx*13f,19f+cy*13f,pen)};canvas.drawCircle(20f,19f,2.6f,pen)}
                    "privacy"->{pen.style=Paint.Style.STROKE;val shield=Path().apply{moveTo(20f,6f);lineTo(32f,11f);lineTo(30f,24f);quadTo(28f,30f,20f,35f);quadTo(12f,30f,10f,24f);lineTo(8f,11f);close()};canvas.drawPath(shield,pen);canvas.drawLine(14f,20f,18f,24f,pen);canvas.drawLine(18f,24f,27f,15f,pen)}
                    else->{pen.style=Paint.Style.STROKE;canvas.drawArc(RectF(8f,12f,32f,36f),190f,160f,false,pen);pen.style=Paint.Style.FILL;canvas.drawCircle(20f,30f,2f,pen);for(i in 0..4){val angle=Math.toRadians(168.0-i*39.0);canvas.drawCircle(20f+16f*cos(angle).toFloat(),30f-16f*sin(angle).toFloat(),2f,pen)}}
                }
                pen.style=Paint.Style.FILL;canvas.restore()
            }
        }
        card.addView(icon,LinearLayout.LayoutParams(dp(40),dp(40)))
        card.addView(text(title,19f).apply{setPadding(0,dp(9),0,0)},LinearLayout.LayoutParams(-1,dp(36)))
        card.addView(text(subtitle,14f,muted),LinearLayout.LayoutParams(-1,dp(24)))
        body.addView(card,LinearLayout.LayoutParams(-1,dp(136)));space(12)
    }
    private fun layoutPage(){
        section("选择布局")
        val layouts=group()
        // 选中后再次点击不再空转：直接进键盘高度/按键布局编辑页（ReferenceHeightActivity）。
        // 未选中时点它仍然是「选中全键盘」，并顺手打开同一个编辑页。
        row(layouts,"全键盘",if(prefs.layout!="t9")"已选择" else "26 个字母按键"){
            prefs.layout="qwerty"
            startActivity(Intent(this,ReferenceHeightActivity::class.java))
        }
        row(layouts,"九宫格",if(prefs.layout=="t9")"已选择 · 调整" else "设置并使用"){
            startActivity(Intent(this,T9SettingsActivity::class.java))
        }
    }

    /**
     * 模糊拼音页：八对开关，默认全关。
     *
     * 逻辑与 `FuzzyPinyinSettingsFragment` 一致：每一对都直接写进当前方案 `patch:` 段的
     * `speller/algebra`（[FuzzyPinyinIntegration.apply]），部署成功才更新界面；部署失败
     * 保留引擎里的旧状态并显示原因，不会只改界面不改引擎。读取与部署都跑在本 Activity
     * 的 [activityScope] 上，页面重建（`render()`）不重复问引擎。
     */
    private fun fuzzyPage(){
        if(!fuzzyLoaded){
            fuzzyLoaded=true
            fuzzyWorking=true
            fuzzyStatus="正在读取当前输入方案…"
            loadFuzzy()
        }
        space(10)
        section("模糊拼音")
        fuzzyStatus?.let{builder.note(it)}
        val state=fuzzyState
        if(state?.canEdit==false)builder.note("外部目录只能查看。")
        val card=group()
        val enabled=!fuzzyWorking && state?.canEdit==true
        FuzzyPair.entries.forEach{pair->
            toggle(card,pair.label,state?.pairs?.contains(pair)==true){checked->
                val current=fuzzyState
                // 部署中或外部目录模式下开关不可用：立即重画把滑杆复位，不留假状态。
                if(!enabled || current==null){render();return@toggle}
                if(checked==current.pairs.contains(pair))return@toggle
                changeFuzzy(current,if(checked)current.pairs+pair else current.pairs-pair)
            }
        }
    }

    /** 读取引擎状态；旧版「全部模糊音」布尔值在这里一次性迁移成八对全开。 */
    private fun loadFuzzy(){
        activityScope.launch{
            try{
                var loaded=FuzzyPinyinIntegration.read()
                if(loaded.pairs.isEmpty() && loaded.canEdit && prefs.fuzzyPinyin && !prefs.fuzzyPairsMigrated){
                    loaded=FuzzyPinyinIntegration.apply(loaded,FuzzyPinyinRules.all())
                    prefs.fuzzyPairsMigrated=true
                    prefs.fuzzyPairs=FuzzyPinyinRules.encode(loaded.pairs)
                    fuzzyStatus="已把旧版「全部模糊音」迁移成八对规则。"
                }else{
                    prefs.fuzzyPairs=FuzzyPinyinRules.encode(loaded.pairs)
                    fuzzyStatus=null
                }
                fuzzyState=loaded
            }catch(cancelled:CancellationException){
                throw cancelled
            }catch(error:Exception){
                fuzzyStatus=error.message?:"无法读取当前模糊音配置"
            }finally{
                fuzzyWorking=false
                if(!isDestroyed)render()
            }
        }
    }

    /** 写入一组新的对集合：部署成功才替换页面状态，失败保留引擎里的旧状态。 */
    private fun changeFuzzy(expected:FuzzyPinyinIntegration.State,pairs:Set<FuzzyPair>){
        if(fuzzyWorking)return
        fuzzyWorking=true
        fuzzyStatus="正在部署，请稍候…"
        render()
        activityScope.launch{
            try{
                val next=FuzzyPinyinIntegration.apply(expected,pairs)
                fuzzyState=next
                prefs.fuzzyPairs=FuzzyPinyinRules.encode(next.pairs)
                fuzzyStatus=null
                Toast.makeText(this@SmartSettingsActivity,"模糊拼音已更新",Toast.LENGTH_SHORT).show()
            }catch(cancelled:CancellationException){
                throw cancelled
            }catch(error:Exception){
                fuzzyState=expected.takeIf{error is FuzzyDeployFailure && error.restored}
                fuzzyStatus=error.message?:"无法更改模糊音配置"
            }finally{
                fuzzyWorking=false
                if(!isDestroyed)render()
            }
        }
    }

    /**
     * 输入页：一页可滚动的设置行，页面底部不再固定演示键盘。
     *
     * 行集由 [InputPagePlan] 按当前键盘形态给出（全键盘 / 九宫格），每个开关都写进
     * 真实的偏好或方案规则；需要看效果的地方用页面内的动效卡片循环预览。
     */
    private fun inputPage(){
        space(10)
        section("输入")
        val rows=InputPagePlan.rows(prefs.layout,prefs.correction)
        val card=group()
        rows.forEach { rowId ->
            when(rowId){
                InputPageRow.CORRECTION -> toggle(card,"拼音纠错",prefs.correction,
                    summary="自动找回正确候选"){
                    prefs.correction=it;render()
                }
                InputPageRow.CORRECTION_STYLES -> {
                    card.addView(correctionStyleChips(),LinearLayout.LayoutParams(-1,dp(58)))
                    row(card,"更多纠错样式",CorrectionStyle.labels[CorrectionStyleSpans.selected(this)].orEmpty()){
                        startActivity(Intent(this,CorrectionStyleActivity::class.java))
                    }
                }
                // 「整句候选」「滑行输入」改用下面的动效卡片：说明 + 开关 + 循环预览。
                InputPageRow.SENTENCE -> Unit
                InputPageRow.FUZZY -> {
                    // 模糊音的真实开关在方案规则里，页面只显示最近一次读到的结果；
                    // 旧版「全部模糊音」布尔值还没进本页迁移时，如实说明。
                    val fuzzyPairs=FuzzyPinyinRules.parse(prefs.fuzzyPairs)
                    val fuzzyValue=when{
                        fuzzyPairs.isNotEmpty()->FuzzyPinyinRules.summary(fuzzyPairs)
                        prefs.fuzzyPinyin->"旧设置待迁移"
                        else->FuzzyPinyinRules.summary(emptySet())
                    }
                    row(card,"模糊拼音",fuzzyValue){open("fuzzy")}
                }
                InputPageRow.GLIDE -> Unit
                InputPageRow.PINYIN_CURSOR -> {
                    val pinyinGesture=PinyinGesturePrefs(this)
                    toggle(card,"拼音光标移动",pinyinGesture.enabled,
                        summary="拼音未上屏也能移光标"){
                        pinyinGesture.enabled=it
                    }
                }
            }
        }
        // 进阶项各用一张卡：上半是标题、一句人话和开关，下半循环播放这个开关生效后的样子。
        if(rows.contains(InputPageRow.SENTENCE)){
            space(12)
            builder.motionCard(
                title="整句候选",
                summary="整句直接排到候选首位",
                value=prefs.charGrammarRerank,
                badge=true,
                preview=motionPreview(SmartKeyboardPreview.MotionDemo.SENTENCE,prefs.charGrammarRerank,"整句候选动态预览"),
            ){prefs.charGrammarRerank=it}
            space(12)
            val glide=GlidePrefs(this)
            builder.motionCard(
                title="滑行输入",
                summary="划过字母直接上词",
                value=glide.enabled,
                badge=true,
                preview=motionPreview(SmartKeyboardPreview.MotionDemo.GLIDE,glide.enabled,"滑行输入动态预览"),
            ){glide.enabled=it}
        }
        space()
        section("拼音与候选")
        val chinese=group()
        row(chinese,"拼音方案","全拼 / 小鹤双拼"){startActivity(Intent(this,FlypySettingsActivity::class.java))}
        row(chinese,"短信验证码",if(SmsCodeInbox.isAvailable(this))"已开启" else "未开启"){startActivity(Intent(this,SmsCodeSettingsActivity::class.java))}
        row(chinese,"数字记忆",if(AppPrefs.defaultInstance().numberMemory.numberMemoryEnabled.getValue())"已开启" else "已关闭"){startActivity(Intent(this,NumberMemoryActivity::class.java))}
        toggle(chinese,"候选中显示表情",prefs.candidateEmoji,summary="候选行里混排表情"){prefs.candidateEmoji=it}
        row(chinese, "触点校准", if (PinyinTouchCalibration.isEnabled(this)) "已开启" else "已关闭") {
            startActivity(Intent(this, PinyinTouchCalibrationActivity::class.java))
        }
        row(chinese,"整句模型","切换"){startActivity(Intent(this,ModelManagerActivity::class.java))}
        row(chinese,"语音模型",if(com.liyu.ime.voice.VoiceModelStore.status(this)==com.liyu.ime.voice.VoiceModelStore.Status.READY)"已下载" else "未下载"){startActivity(Intent(this,com.liyu.ime.voice.VoiceModelActivity::class.java))}
        chinese.addView(text(ModelManagerStore.currentLabel(DataManager.userDataDir),14f,muted).apply{
            modelLabelView=this
            setPadding(dp(16),0,dp(16),dp(12));setOnClickListener{startActivity(Intent(this@SmartSettingsActivity,ModelManagerActivity::class.java))}
        })
        space()
        // 词联想（实验性）：纯本地自学习的二元联想，越用越准，不联网、不上传。
        // 绿芽由 toggle 的 badge 参数提供（与 SettingsBuilder.experimentalRow 共用同一个
        // 图标与语义），标题里的「实验性」与 summary 保留说明。
        val associationPrefs=com.liyu.data.prefs.WordAssociationPrefs.from(this)
        val association=group()
        builder.toggle(association,"词语联想（实验性）",associationPrefs.enabled.getValue(),
            summary="只在本机学习词对，不联网",badge=true){associationPrefs.enabled.setValue(it);render()}
        if(associationPrefs.enabled.getValue()){
            // 通用后续词：随包两张搭配表（语料挖掘 + 人工精选）要不要参与补位。偏好早就在
            // 生效（GenericAssociationStore.enabledByPrefs），此前没有设置行，用户只能连
            // 自学习一起关掉。它属于同一个数据集，所以跟着总开关一起收起：总开关关掉时
            // 它没有意义，这一页对联想子项一直是「藏」而不是「灰」。
            toggle(association,"通用后续词（语料/模型）",associationPrefs.genericAssociation.getValue(),
                summary="用随包语料补位搭配"){
                applySetting{associationPrefs.genericAssociation.setValue(it)}
            }
            val limits=listOf(1000,3000,5000,10000)
            row(association,"联想记忆词对","${associationPrefs.limit.getValue()} 对"){
                val current=limits.indexOf(associationPrefs.limit.getValue()).let{if(it>=0)it else 2}
                choose("联想记忆词对",limits.map{"$it 对"},current){associationPrefs.limit.setValue(limits[it]);render()}
            }
            val days=listOf(7,30,90,365)
            row(association,"未使用保留天数","${associationPrefs.expireDays.getValue()} 天"){
                val current=days.indexOf(associationPrefs.expireDays.getValue()).let{if(it>=0)it else 1}
                choose("未使用保留天数",days.map{"$it 天"},current){associationPrefs.expireDays.setValue(days[it]);render()}
            }
            val counts=listOf(1,2,3)
            row(association,"最少共现次数","${associationPrefs.minCount.getValue()} 次"){
                val current=counts.indexOf(associationPrefs.minCount.getValue()).let{if(it>=0)it else 0}
                choose("最少共现次数",counts.map{"$it 次"},current){associationPrefs.minCount.setValue(counts[it]);render()}
            }
            row(association,"清除已学联想","只删本机数据"){
                choose("清除已学联想",listOf("保留","清除"),0){
                    if(it==1){WordAssociationController.shared.clear();Toast.makeText(this,"已清除学到的联想",Toast.LENGTH_SHORT).show()}
                    render()
                }
            }
        }
        space()
        section("手势")
        val experimental=group()
        row(experimental,"拨动输入",if(GlidePrefs(this).enabled)"滑行开启时暂停" else when(prefs.flickDirection){FlickDirection.OFF->"已关闭";FlickDirection.UP->"上拨";FlickDirection.DOWN->"下拨"}){open("keys")}
        // 长按字母移动光标：与「拼音光标移动」同域，但属于手势，放在手势分组，
        // 让首卡的行集与参考一致（全键盘五项、九宫格两项）。
        val cursorGesture=CursorGesturePrefs(this)
        toggle(experimental,"长按字母移动光标",cursorGesture.enabled,summary="按住字母左右拖动移光标"){
            cursorGesture.enabled=it
        }
        // 这两项以前只是静态文案行；现在是真开关，分别门控候选过滤与成对符号。
        toggle(experimental,"中英文混输",prefs.mixedInput,
            summary="关闭后候选里不再出现纯英文词"){
            prefs.mixedInput=it
        }
        toggle(experimental,"成对符号",prefs.pairPunctuation,
            summary="括号引号成对插入与删除"){
            prefs.pairPunctuation=it
        }
    }
    /**
     * 拼音纠错打开后的三种样式：原输入·下划线 / 建议拼音·高亮 / 原输入·无标记。
     * 每一枚都是同一段示例文本按真实样式渲染，点一下写入 `correction_style`。
     */
    private fun correctionStyleChips():View{
        val styles=listOf("underline","highlight","plain")
        val store=getSharedPreferences("smart_input",MODE_PRIVATE)
        val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;setPadding(dp(12),0,dp(12),dp(8))}
        fun paintChip(id:String,container:LinearLayout,sample:TextView){
            val chosen=id==CorrectionStyleSpans.selected(this)
            container.background=GradientDrawable().apply{
                setColor(if(chosen) Color.argb(0x1f,0x17,0x8e,0xd0) else trackColor)
                cornerRadius=dp(12).toFloat()
                setStroke(dp(2),if(chosen) 0xff178ed0.toInt() else Color.TRANSPARENT)
            }
            container.contentDescription=CorrectionStyle.labels[id]
            sample.text=CorrectionStyleSpans.render(CorrectionStyle.plan("nihoa","nihao",id))
            sample.setTextColor(if(chosen) ink else muted)
        }
        styles.forEachIndexed { index,id->
            val container=LinearLayout(this).apply{gravity=Gravity.CENTER}
            val sample=text("",15f,ink).apply{gravity=Gravity.CENTER;maxLines=1}
            container.addView(sample,LinearLayout.LayoutParams(-1,-1))
            paintChip(id,container,sample)
            container.setOnClickListener{
                store.edit().putString("correction_style",id).apply()
                render()
            }
            row.addView(container,LinearLayout.LayoutParams(0,dp(46),1f).apply{
                if(index>0)leftMargin=dp(8)
            })
        }
        return row
    }
    private fun displayPage(){
        val scroll=root.getChildAt(1) as ScrollView
        root.removeView(scroll)
        val keyboardPreview=SmartKeyboardPreview(this).apply{dark=this@SmartSettingsActivity.dark;keyboardBodyHeight=keyboardHeight();showGestureHints=false;showBottomBar=true}
        // 顶部常驻预览也吃同一份快照：底部功能栏开关关掉时它不再硬画 🌐/🎤。
        trackPreview(keyboardPreview)
        root.addView(keyboardPreview,LinearLayout.LayoutParams(-1,-2).apply{setMargins(dp(16),dp(7),dp(16),dp(10))})
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val g=group()
        // 候选字号与候选窗口（显示/布局/位置）都在本页，是候选外观的唯一入口。
        // 段位与 SmartInputPrefs.CANDIDATE_SIZE_TIERS 对齐：旧值 28/32 容错映射到大档（24）。
        val candidateSize=prefs.candidateSize
        val candidateCurrent=if(candidateSize<=0) 1 else when {
            candidateSize<=SmartInputPrefs.CANDIDATE_SIZE_TIERS[0] -> 0
            candidateSize<=SmartInputPrefs.CANDIDATE_SIZE_TIERS[1] -> 1
            else -> SmartInputPrefs.CANDIDATE_SIZE_TIERS.lastIndex
        }
        val candidateTrack=LinearLayout(this).apply{
            gravity=Gravity.CENTER_VERTICAL;background=rounded(trackColor,SettingsPalette.RADIUS_PILL);setPadding(dp(3),dp(3),dp(3),dp(3))
            listOf("小","标准","大").forEachIndexed{i,s->addView(text(s,14f,if(i==candidateCurrent)ink else muted).apply{gravity=Gravity.CENTER;background=if(i==candidateCurrent)rounded(selectedColor,SettingsPalette.RADIUS_SEGMENT) else null;setOnClickListener{prefs.candidateSize=SmartInputPrefs.CANDIDATE_SIZE_TIERS[i];render()}},LinearLayout.LayoutParams(0,dp(30),1f))}
            layoutParams=LinearLayout.LayoutParams(dp(172),dp(36))
        }
        builder.rowWithControl(g,"候选文字",candidateTrack)
        // 候选窗口的显示/布局/位置三项与候选字号同域，统一留在本页；
        // 「更多设置 → 候选窗口」入口已删除，这里是唯一入口。
        val candidates=AppPrefs.defaultInstance().candidates
        row(g,"候选窗口",getString(candidates.mode.getValue().stringRes)){
            val modes=PopupCandidatesMode.entries
            choose("显示候选窗口",modes.map{getString(it.stringRes)},modes.indexOf(candidates.mode.getValue())){candidates.mode.setValue(modes[it]);render()}
        }
        row(g,"候选窗口布局",getString(candidates.layout.getValue().stringRes)){
            val layouts=PopupCandidatesLayout.entries
            choose("候选窗口布局",layouts.map{getString(it.stringRes)},layouts.indexOf(candidates.layout.getValue())){candidates.layout.setValue(layouts[it]);render()}
        }
        row(g,"候选窗口位置",getString(candidates.position.getValue().stringRes)){
            val positions=PopupPosition.entries
            choose("候选窗口位置",positions.map{getString(it.stringRes)},positions.indexOf(candidates.position.getValue())){candidates.position.setValue(positions[it]);render()}
        }
        // 底部功能栏（地球/语音行）只在键盘外观上有可见效果，所以放在「显示」。
        val keyboardPrefs=AppPrefs.defaultInstance().keyboard
        val displayPrefs=ReferenceDisplayPrefs(this)
        row(g,"键面文字",when(displayPrefs.keyTextSize){20->"小";28->"大";else->"标准"}){choose("键面文字",listOf("小","标准","大"),listOf(20,24,28).indexOf(displayPrefs.keyTextSize)){displayPrefs.keyTextSize=listOf(20,24,28)[it];render()}}
        row(g,"粗细",if(displayPrefs.keyBold)"粗体" else "普通"){choose("键面文字粗细",listOf("普通","粗体"),if(displayPrefs.keyBold)1 else 0){displayPrefs.keyBold=it==1;render()}}
        row(g,"候选粗细",if(prefs.candidateBold)"粗体" else "普通"){choose("候选文字粗细",listOf("普通","粗体"),if(prefs.candidateBold)1 else 0){prefs.candidateBold=it==1;render()}}
        row(g,"字母显示",if(prefs.uppercaseLabels)"始终大写" else "随输入状态"){choose("字母显示",listOf("随输入状态","始终大写"),if(prefs.uppercaseLabels)1 else 0){prefs.uppercaseLabels=it==1;render()}}
        row(g,"布局",if(prefs.layout=="t9")"九宫格" else "全键盘"){open("layout")}
        // 键盘高度与悬浮面板不透明度同属「键盘本体多大、多透」的观感，放在一起；
        // 高度页是独立 Activity（标题已改为「全键盘布局」，同一页也能调按键布局与数字页形态），
        // 这里只做入口。标题跟着改，点开前后说的是同一件事。
        val bodyHeight=prefs.referenceKeyboardHeight
        row(g,"全键盘布局",if(bodyHeight==ReferenceQwertyGeometry.DEFAULT_BODY_HEIGHT)"标准" else "$bodyHeight dp"){
            startActivity(Intent(this,ReferenceHeightActivity::class.java))
        }
        // 悬浮面板不透明度：滑杆拖动时预览里的悬浮键盘即时变透明，松手才写盘。
        space(12)
        val alphaPreview=floatingAlphaPreview(prefs.floatingPanelAlpha)
        builder.sliderCard(
            title=getString(R.string.floating_alpha_title),
            summary="30% 最透，100% 不透明",
            value=prefs.floatingPanelAlpha,
            min=SmartInputPrefs.FLOATING_ALPHA_RANGE.first,
            max=SmartInputPrefs.FLOATING_ALPHA_RANGE.last,
            unitFormat=getString(R.string.floating_alpha_unit),
            preview=alphaPreview,
            onValueChanged={alphaPreview.panelAlphaPercent=it},
            onValueCommitted={prefs.floatingPanelAlpha=it},
        )
        // 底部功能栏：展开时键盘变矮、收起时按键变高，循环演示这个差别。
        space(12)
        builder.motionCard(
            title="显示底部功能栏",
            summary="关闭后键盘更矮",
            value=keyboardPrefs.showFooterBar.getValue(),
            preview=motionPreview(SmartKeyboardPreview.MotionDemo.FOOTER_BAR,keyboardPrefs.showFooterBar.getValue(),
                "底部功能栏动态预览",showFooter=true),
        ){keyboardPrefs.showFooterBar.setValue(it);refreshPreviews()}
        space();val theme=group()
        // 这一组只剩「主题」（浅色/深色这一档，不是键盘主题）：默认设计就是 iOS 风格，
        // 「配色」那一行与它重复，已删除（配色跟随主题模式，见 applyKeyboardAppearance）。
        // 「键盘主题」行也早已删除：仓库里只有一个内置键盘主题（见 ThemeFallback）。
        // 摘要与勾选全部从偏好现读；写偏好的动作统一走 applySetting（先写盘、再换
        // 预览快照、最后按 pref 重建本页），不再每行各写一套。
        val mode=themeModeOption()
        row(theme,"主题",when(mode){1->"浅色";2->"深色";else->"跟随系统"}){
            choose("主题",listOf("跟随系统","浅色","深色"),mode){ index->
                setUiMode(listOf(AppPrefs.Advanced.UiMode.AUTO,AppPrefs.Advanced.UiMode.LIGHT,AppPrefs.Advanced.UiMode.DARK)[index])
                render()
            }
        }
        space();val icon=group();builder.row(icon,"应用图标",iconName(),summary="由桌面刷新"){
            choose("应用图标",listOf("默认","蓝色","绿色"),listOf("默认","蓝色","绿色").indexOf(iconName()).coerceAtLeast(0)){if(!SmartIconSwitcher.select(this,listOf("default","blue","green")[it]))Toast.makeText(this,"图标切换失败",Toast.LENGTH_SHORT).show();render()}
        }
    }

    /**
     * 「主题」行的取值：[followSystemDayNight] 关掉时（用户手选了具体配色）按当前配色的明暗
     * 说话，否则说「跟随系统」。以前这一行只看 uiMode，选出深色配色后它仍写着「跟随系统」。
     */
    private fun themeModeOption():Int{
        if(ThemeManager.prefs.followSystemDayNight.getValue())return 0
        return if(activeSchemeIsDark())2 else 1
    }

    /** 当前生效配色的明暗；取不到配色信息时退回本页的深浅。 */
    private fun activeSchemeIsDark():Boolean=runCatching{
        val scheme=ColorManager.activeColorScheme
        val raw=scheme["keyboard_back_color"]?:scheme["back_color"]?:return@runCatching dark
        androidx.core.graphics.ColorUtils.calculateLuminance(com.liyu.util.ColorUtils.parseColor(raw))<.5
    }.getOrDefault(dark)

    /**
     * 「写偏好 → 需要立刻回显」的统一入口。
     *
     * 顺序固定：先写盘，再让预览换快照（局部重画，不重建视图），最后按偏好重建本页刷新
     * 摘要与勾选。以前主题行是「写盘 + render()」，开关行是「只写盘」，所以行摘要和
     * 兄弟预览都不跟手。已经自己写过盘的路径（主题切换是异步的）也可以空写一次，只借用
     * 这个「回读 pref 再刷新」的收尾。
     */
    private fun applySetting(write:()->Unit={}){
        write()
        refreshPreviews()
        render()
    }

    /**
     * 让本页所有预览按当前偏好重画一次。
     *
     * 预览读的是页面级快照，所以开关回调里必须重新取快照并通知全部已注册预览；只让被点的
     * 那张卡片 `applySwitchState` 会让兄弟预览继续按旧快照画（角标/功能栏就是这么冲突的）。
     */
    private fun refreshPreviews(){
        previewState=SmartKeyboardPreview.State.fromPrefs()
        previewViews.forEach{it.applyState(previewState)}
    }

    /** 登记预览并给它当前快照；注册表随页面重建清空。 */
    private fun <T:SmartKeyboardPreview> trackPreview(view:T):T{
        view.applyState(previewState)
        previewViews.add(view)
        return view
    }

    private fun applyKeyboardAppearance(index:Int){
        val schemes=ThemeManager.activeTheme.presetColorSchemes
        val currentId=ThemeManager.prefs.normalModeColor.getValue()
        val current=schemes[currentId]?:schemes["default"]?:schemes.values.firstOrNull()
        ThemeManager.prefs.followSystemDayNight.setValue(index==0)
        if(index!=0){
            val link=if(index==2)"dark_scheme" else "light_scheme"
            val linked=current?.get(link)?:schemes["default"]?.get(link)
            // 这一处是按 day/night 链接推导出来的配色，不是用户手选的，不能把「跟随系统」关掉。
            if(linked!=null && linked in schemes)ColorManager.setColorScheme(linked,keepFollowingSystemDayNight=true)
        }
        val night=resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK==Configuration.UI_MODE_NIGHT_YES
        ColorManager.onSystemNightModeChange(if(index==0)night else index==2)
    }

    private fun currentUiModeIndex():Int=when(selectedUiMode()){
        AppPrefs.Advanced.UiMode.LIGHT->1
        AppPrefs.Advanced.UiMode.DARK->2
        else->0
    }
    private fun iconName():String=runCatching{
        when{packageManager.getComponentEnabledSetting(ComponentName(packageName,"com.liyu.ime.BlueLauncherAlias"))==PackageManager.COMPONENT_ENABLED_STATE_ENABLED->"蓝色";packageManager.getComponentEnabledSetting(ComponentName(packageName,"com.liyu.ime.GreenLauncherAlias"))==PackageManager.COMPONENT_ENABLED_STATE_ENABLED->"绿色";else->"默认"}
    }.getOrDefault("默认")
    private fun keysPage(){
        // 官方 1.5 的按键页分组顺序：长按 / 数字键 / 拨动输入 / 角标。
        // 本项目的「退格手势」自成一组，放在官方四组之后，不打乱顺序。
        // 每个开关连同它的预览都在同一张卡里：卡外不再挂示意图，也不写长说明段落。
        section("长按")
        // 长按回车换行：标题 + 开关 + 循环预览（按住回车下沉，键上画出「换行」）。
        builder.motionCard(
            title="长按回车换行",
            summary="按住回车插入换行",
            value=prefs.holdReturnLineBreak,
            preview=motionPreview(SmartKeyboardPreview.MotionDemo.ENTER_HOLD,prefs.holdReturnLineBreak,"长按回车动态预览"),
        ){prefs.holdReturnLineBreak=it;refreshPreviews()}
        space(12)
        val hold=group()
        val cursorGesture=CursorGesturePrefs(this)
        toggle(hold,"长按字母移动光标",cursorGesture.enabled,summary="按住字母左右拖动移光标"){cursorGesture.enabled=it}

        space(12);section("数字键")
        val numbers=group()
        val t9NumberPage=prefs.numberPageStyle==NumberPageLayout.STYLE_T9
        // 选项顺序与默认值保持一致：没选过的人拿到「九宫格面板」，显式选过横排的仍显示横排。
        row(numbers,"全键盘 123",if(t9NumberPage)"九宫格面板（默认）" else "横排数字页"){
            choose("全键盘 123",listOf("九宫格面板","横排数字页"),if(t9NumberPage)0 else 1){index->
                prefs.numberPageStyle=if(index==0)NumberPageLayout.STYLE_T9 else NumberPageLayout.STYLE_ROW
                render()
            }
        }
        // 0 的位置只对九宫格键盘自己的数字页有视觉意义（T9Window.displayedFunctions 把七槽
        // 里的 0 与底排第一格对调）。全键盘 123 的两种页面都没有第二种摆法：新面板末行固定
        // `. 0 ⌫`（0 在 8 正下方，NumberPadSpec.from），横排页又把 0 钉在数字行末位。所以
        // 这里只在九宫格键盘下出现，不再留一个点了没有变化的开关。
        val zeroApplies=prefs.layout=="t9"
        if(zeroApplies){
            row(numbers,"数字页的 0",if(prefs.numberPageZero==NumberPageLayout.ZERO_BOTTOM)"在下面（默认）" else "在右边"){
                choose("数字页的 0",listOf("在右边","在下面"),if(prefs.numberPageZero==NumberPageLayout.ZERO_BOTTOM)1 else 0){index->
                    prefs.numberPageZero=if(index==1)NumberPageLayout.ZERO_BOTTOM else NumberPageLayout.ZERO_RIGHT
                    render()
                }
            }
        }
        // 数字页长什么样就在这张卡里看：示意图作为卡内最后一块，不挂到卡外。
        compactPreview(numbers,numberPage=prefs.numberPageStyle)

        space(12);section("拨动输入")
        val direction=prefs.flickDirection
        gestureUp=direction==FlickDirection.UP
        val demoCard=group().apply{setPadding(dp(12),dp(12),dp(12),dp(12))}
        demoCard.addView(builder.segmentsView(listOf("关闭","上拨","下拨"),direction.ordinal){prefs.flickDirection=FlickDirection.entries[it];render()})
        val demonstration=FrameLayout(this).apply{background=rounded(trackColor,16);contentDescription=if(gestureUp)"向上拨动 Q 预览" else "向下拨动 Q 预览"}
        val binding=prefs.binding("q",gestureUp)
        val value=if(binding==null)"1" else KeyBindingLabels.label(binding)
        val demoKey=text("Q",27f).apply{gravity=Gravity.CENTER}
        val cap=FrameLayout(this).apply{background=rounded(selectedColor,10);addView(demoKey,FrameLayout.LayoutParams(-1,-1))}
        cap.addView(text(KeyBindingLabels.corner(binding).ifEmpty{if(binding=="text:")"" else "1"},11f,muted).apply{gravity=Gravity.TOP or Gravity.END;setPadding(0,dp(3),dp(4),0)},FrameLayout.LayoutParams(-1,-1))
        demonstration.addView(cap,FrameLayout.LayoutParams(dp(54),dp(62),Gravity.CENTER))
        val demoResult=text(if(direction==FlickDirection.OFF)"已关闭" else "",15f,0xff169bdd.toInt()).apply{gravity=Gravity.CENTER;maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END}
        demonstration.addView(demoResult,FrameLayout.LayoutParams(-1,dp(30),if(gestureUp)Gravity.TOP else Gravity.BOTTOM))
        var startY=0f
        demonstration.setOnTouchListener{_,event->
            // Only a gesture starting near Q belongs to the demo; the surrounding
            // card remains a scroll surface, especially on a short landscape screen.
            if(event.actionMasked==MotionEvent.ACTION_DOWN &&
                (kotlin.math.abs(event.x-demonstration.width/2f)>dp(48) || kotlin.math.abs(event.y-demonstration.height/2f)>dp(48))) return@setOnTouchListener false
            when(event.actionMasked){
                MotionEvent.ACTION_DOWN->{startY=event.y;demonstration.parent?.requestDisallowInterceptTouchEvent(true);true}
                MotionEvent.ACTION_MOVE->{val moved=if(gestureUp)startY-event.y else event.y-startY;val selected=direction!=FlickDirection.OFF&&moved>dp(16);demoKey.text=if(selected)KeyBindingLabels.corner(binding).ifEmpty{if(binding=="text:")"" else "1"} else "Q";demoResult.text=if(selected)value else "";cap.translationY=(event.y-startY).coerceIn(-dp(12).toFloat(),dp(12).toFloat());true}
                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{demoKey.text="Q";demoResult.text=if(direction==FlickDirection.OFF)"已关闭" else "";cap.translationY=0f;demonstration.parent?.requestDisallowInterceptTouchEvent(false);true}
                else->false
            }
        }
        demoCard.addView(demonstration,LinearLayout.LayoutParams(-1,dp(128)).apply{topMargin=dp(12)})
        if(direction==FlickDirection.OFF){
            space(10)
            val backspaceOnly=group()
            toggle(backspaceOnly,"退格键",prefs.flickBackspaceOnly,
                summary="方向关闭时 ⌫ 仍可拨动"){prefs.flickBackspaceOnly=it;render()}
        }
        if(direction!=FlickDirection.OFF){
            space(12);section(if(gestureUp)"↑ 上拨内容" else "↓ 下拨内容")
            val card=group().apply{setPadding(dp(8),dp(10),dp(8),dp(8))}
            card.addView(builder.segmentsView(listOf("全键盘","九宫格"),if(keyPreviewLayout=="t9")1 else 0){keyPreviewLayout=if(it==1)"t9" else "qwerty";render()})
            val keyboard=SmartKeyboardPreview(this).apply{
                dark=this@SmartSettingsActivity.dark;gestureUp=this@SmartSettingsActivity.gestureUp
                layoutOverride=keyPreviewLayout;showCandidates=false;keyboardBodyHeight=ReferenceQwertyGeometry.DEFAULT_BODY_HEIGHT
                contentDescription="按键绑定预览"
                onKeyAnchor={key,_->chooseBinding(key)}
            }
            bindingPreview=trackPreview(keyboard)
            card.addView(keyboard,LinearLayout.LayoutParams(if(resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE)dp(384) else -1,-2).apply{topMargin=dp(12);gravity=Gravity.CENTER_HORIZONTAL})
            card.addView(text("恢复默认内容",16f,0xff168fdf.toInt()).apply{
                setPadding(dp(10),0,0,0);setOnClickListener{
                    GlassDialog.confirm(this@SmartSettingsActivity,
                        "恢复${if(gestureUp)"上拨" else "下拨"}默认内容？",
                        "清除这个方向的自定义绑定，另一方向保留。",
                        "恢复"){prefs.resetBindings(gestureUp);render()}
                }
            },LinearLayout.LayoutParams(-1,dp(48)))
            space();val g=group();row(g,"数字与符号按键","编辑"){choose("选择按键",("1234567890,.!?;:'\"()[]{}-_/@".map{it.toString()}),0){index->chooseBinding("1234567890,.!?;:'\"()[]{}-_/@"[index].toString())}}
        }else{
            bindingPreview=null
        }

        space(12);section("退格手势")
        val backspace=group()
        toggle(backspace,"退格手势",prefs.backspaceGesture,
            summary="按住 ⌫ 连删，滑得越远越快"){prefs.backspaceGesture=it;render()}
        if(prefs.backspaceGesture){
            toggle(backspace,"长按左划加速",prefs.backspaceSwipeAccel,
                summary="左右滑动改变删除速度"){prefs.backspaceSwipeAccel=it;render()}
            if(prefs.backspaceSwipeAccel){
                val presets=SmartInputPrefs.BACKSPACE_SWIPE_SPEED_PRESETS
                val names=listOf("保守","标准","灵敏")
                val current=presets.indexOfFirst{it==prefs.backspaceSwipeSpeed}.takeIf{it>=0}?:1
                row(backspace,"加速灵敏度",names[current]){choose("加速灵敏度",names,current){prefs.backspaceSwipeSpeed=presets[it];render()}}
            }
            toggle(backspace,"手势内右滑恢复",prefs.backspaceGestureUndo,
                summary="同一手势右滑补回删除"){prefs.backspaceGestureUndo=it}
            // 「拨动清空连续上屏」改用带预览的卡片，放在本组之后。
        }
        if(prefs.backspaceGesture){
            space(12)
            builder.motionCard(
                title="拨动清空连续上屏",
                summary="下拨 ⌫ 清空本次上屏",
                value=prefs.backspaceFlickClear,
                preview=motionPreview(SmartKeyboardPreview.MotionDemo.BACKSPACE_FLICK,prefs.backspaceFlickClear,"退格拨动动态预览"),
            ){prefs.backspaceFlickClear=it;refreshPreviews()}
        }

        space(12);section("角标")
        val keyboardPrefs=AppPrefs.defaultInstance().keyboard
        // 角标＝键帽左上角的拨动符号，提示＝主题给按键配的小字；两者都由键盘实时读偏好。
        // 「显示按键角标」带一枚循环预览：符号逐个亮起，关掉时只剩字母。
        builder.motionCard(
            title="显示按键角标",
            summary="键帽左上角显示拨动符号",
            value=!keyboardPrefs.hideKeySymbol.getValue(),
            preview=motionPreview(SmartKeyboardPreview.MotionDemo.KEY_BADGE,!keyboardPrefs.hideKeySymbol.getValue(),"按键角标动态预览"),
        // 角标关掉后，「显示按键提示」那张卡里的示意图要跟着重画：只改自己那张卡的演示状态，
        // 兄弟预览仍在按旧快照画角标。局部刷新，不重建整页。
        ){keyboardPrefs.hideKeySymbol.setValue(!it);refreshPreviews()}
        space(12)
        val corner=group()
        toggle(corner,"显示按键提示",!keyboardPrefs.hideKeyHint.getValue(),
            summary="键帽上的小字提示"){keyboardPrefs.hideKeyHint.setValue(!it);refreshPreviews()}
        compactPreview(corner)
    }
    /** 卡内示意图：比整页预览矮，只用来在卡里认出这一组说的是哪个键盘。 */
    private fun compactPreview(parent:LinearLayout,numberPage:String?=null):SmartKeyboardPreview{
        val view=SmartKeyboardPreview(this).apply{
            dark=this@SmartSettingsActivity.dark
            keyboardBodyHeight=176
            showCandidates=false;showBottomBar=false
            showGestureHints=numberPage==null
            this.numberPage=numberPage
            contentDescription=if(numberPage!=null)"数字页示意图" else "按键位置示意图"
        }
        // 与动效卡片的预览条同一套留白：卡片左右各留 10 dp，示意图不贴边。
        parent.addView(view,LinearLayout.LayoutParams(-1,-2).apply{
            setMargins(dp(10),dp(8),dp(10),dp(10))
        })
        return trackPreview(view)
    }
    private fun chooseBinding(key:String){
        val anchor=bindingPreview?:return
        val bounds=anchor.keyBounds(key)?:RectF(anchor.width/2f,0f,anchor.width/2f+1,dp(40).toFloat())
        KeyBindingPopup(this,dark,prefs,key,gestureUp,
            editPhrase={editBinding(key)},changed={anchor.invalidate()},dismissed={render()}).show(anchor,bounds)
    }
    private fun editBinding(key:String){
        val original=prefs.binding(key,gestureUp)
        val dialog=Dialog(this).apply{requestWindowFeature(Window.FEATURE_NO_TITLE);setCanceledOnTouchOutside(true)}
        val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(16),dp(16),dp(12));background=rounded(if(dark)0xff38383b.toInt() else 0xfff2f2f6.toInt(),28)}
        panel.addView(text("${KeyBindingLabels.keyName(key)} ${if(gestureUp)"↑" else "↓"}",20f).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,dp(42)))
        val input=EditText(this).apply{setSingleLine(false);maxLines=3;filters=arrayOf(android.text.InputFilter.LengthFilter(251));hint="自定义";setHintTextColor(muted);setTextColor(ink);textSize=20f;setPadding(dp(14),dp(7),dp(14),dp(7));background=rounded(selectedColor,24);setText(original?.takeIf{it.startsWith("text:")}?.removePrefix("text:")?:"");contentDescription="手势自定义短语"}
        panel.addView(input,LinearLayout.LayoutParams(-1,dp(50)).apply{topMargin=dp(10);bottomMargin=dp(12)})
        val footer=LinearLayout(this)
        footer.addView(text("取消",19f).apply{gravity=Gravity.CENTER;background=rounded(selectedColor,25);setOnClickListener{dialog.dismiss()}},LinearLayout.LayoutParams(0,dp(44),1f).apply{rightMargin=dp(4)})
        val done=text("完成",19f).apply{gravity=Gravity.CENTER;background=rounded(selectedColor,25);setOnClickListener{val value=input.text.toString();if(value.isNotEmpty()){prefs.setBinding(key,gestureUp,"text:$value");dialog.dismiss();render()}}}
        fun updateDone(){done.isEnabled=input.text.isNotEmpty();done.setTextColor(if(done.isEnabled)ink else muted);done.alpha=if(done.isEnabled)1f else 0.55f}
        input.addTextChangedListener(object:android.text.TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){updateDone()}
            override fun afterTextChanged(s:android.text.Editable?){}
        });updateDone()
        footer.addView(done,LinearLayout.LayoutParams(0,dp(44),1f).apply{leftMargin=dp(4)})
        panel.addView(footer);dialog.setContentView(panel);dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show();dialog.window?.setLayout((resources.displayMetrics.widthPixels-dp(64)).coerceAtLeast(dp(260)),-2);input.requestFocus()
        input.post{if(dialog.isShowing)(getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(input,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)}
    }
    private var wheelSettingsScroll=0
    private fun wheelPage(){
        // The reference keeps its live preview and segmented control visible
        // while only the lower settings area scrolls.
        (root.getChildAt(root.childCount-1) as? android.view.ViewGroup)?.let{old->
            root.removeView(old)
            // Keep builder.body attached so group()/row()/toggle() in wheelFunctions and
            // wheelAppearance still append to the visible settings area. Creating a fresh
            // LinearLayout here made all wheel settings render into a detached view.
            old.removeView(body)
        }
        val frame=FrameLayout(this)
        val keyboard=SmartKeyboardPreview(this).apply{
            dark=this@SmartSettingsActivity.dark
            underWheelPreview=true
            showBottomBar=false
            isClickable=false
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        frame.addView(keyboard,FrameLayout.LayoutParams(-1,-1))
        trackPreview(keyboard)
        val wheel=RadialMenuView(this).apply{
            previewDark=this@SmartSettingsActivity.dark
            onKeyboardPreview=true
        }
        frame.addView(wheel,FrameLayout.LayoutParams(-1,-1))
        val previewHeight=(resources.displayMetrics.widthPixels*310f/486f).toInt().coerceIn(dp(150),dp(270))
        root.addView(frame,LinearLayout.LayoutParams(-1,previewHeight))
        wheel.setPreviewMode(true){action->Toast.makeText(this,SmartInputPrefs.LABELS[action]?:RadialMenuGeometry.TIME_LABELS.getOrNull(RadialMenuGeometry.TIME_ACTIONS.indexOf(action))?:action,Toast.LENGTH_SHORT).show()}
        wheel.configurePreview(prefs.wheelSlots,prefs.wheelStyle,prefs.originGlow,prefs.followFinger,prefs.wheelOriginPlacement)
        wheel.configureAppearance(prefs.wheelIconVisibility,prefs.wheelFocusStyle,prefs.wheelCursorPlacement,prefs.wheelMotionStyle)
        root.addView(builder.segmentsView(listOf("功能","外观"),wheelTab){wheelTab=it;wheelSettingsScroll=0;render()},LinearLayout.LayoutParams(-1,dp(34)).apply{setMargins(dp(20),dp(10),dp(20),dp(10))})
        val restoreScroll=wheelSettingsScroll
        val scroll=ScrollView(this).apply{isFillViewport=false;clipToPadding=false;isVerticalScrollBarEnabled=false;isHorizontalScrollBarEnabled=false;setPadding(dp(20),0,dp(20),dp(20))}
        scroll.addView(body);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        if(wheelTab==0){installWheelDrag(frame,wheel);wheelFunctions()}else wheelAppearance()
        scroll.setOnScrollChangeListener{_,_,y,_,_->wheelSettingsScroll=y}
        scroll.post{scroll.scrollTo(0,restoreScroll)}
    }
    @Suppress("DEPRECATION", "ClickableViewAccessibility")
    private fun installWheelDrag(frame:FrameLayout,wheel:RadialMenuView){
        var downX=0f;var downY=0f;var candidate:String?=null;var iconTouch=false
        var dragStarted=false
        var original=prefs.wheelSlots
        var previewOrder=original
        val hold=Runnable{
            candidate?.let{id->
                val shadow=object:View.DragShadowBuilder(wheel){
                    override fun onProvideShadowMetrics(size:Point,touch:Point){size.set(dp(56),dp(56));touch.set(dp(28),dp(28))}
                    override fun onDrawShadow(canvas:Canvas){
                        val p=Paint(Paint.ANTI_ALIAS_FLAG);p.color=trackColor;canvas.drawCircle(dp(28).toFloat(),dp(28).toFloat(),dp(25).toFloat(),p)
                        wheel.drawIcon(canvas,id,dp(28).toFloat(),dp(28).toFloat(),dp(12).toFloat(),ink)
                    }
                }
                val data=ClipData.newPlainText("wheel",id)
                dragStarted=if(Build.VERSION.SDK_INT>=24)wheel.startDragAndDrop(data,shadow,id,0)else wheel.startDrag(data,shadow,id,0)
                if(dragStarted){
                    wheel.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    wheel.editingAction=id
                }
            }
        }
        wheel.setOnTouchListener{_,event->
            when(event.actionMasked){
                MotionEvent.ACTION_DOWN->{
                    downX=event.x;downY=event.y;dragStarted=false
                    candidate=wheel.previewActionAt(event.x,event.y)
                    iconTouch=candidate!=null
                    if(iconTouch){wheel.parent.requestDisallowInterceptTouchEvent(true);wheel.postDelayed(hold,350)}
                }
                // Allow the small drift of a held finger. Once lifted into a drag,
                // system drag events, rather than touch MOVE, own the gesture.
                MotionEvent.ACTION_MOVE->if(!dragStarted&&hypot(event.x-downX,event.y-downY)>dp(18)){candidate=null;wheel.removeCallbacks(hold)}
                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_POINTER_DOWN->{
                    candidate=null;wheel.removeCallbacks(hold)
                    if(!dragStarted)wheel.parent.requestDisallowInterceptTouchEvent(false)
                }
            }
            iconTouch
        }
        // Register on the actual visible preview, not only its parent. All hit
        // testing and drawing now use the renderer's own origin and icon centers.
        wheel.setOnDragListener{_,event->
            val id=event.localState as? String
            if(id !in SmartInputPrefs.ACTIONS)return@setOnDragListener false
            when(event.action){
                DragEvent.ACTION_DRAG_STARTED->{original=prefs.wheelSlots;previewOrder=original;true}
                DragEvent.ACTION_DRAG_ENTERED->{wheel.editingAction=id;true}
                DragEvent.ACTION_DRAG_LOCATION->{
                    val fraction=wheel.previewDropFraction(event.x,event.y)
                    if(fraction!=null&&id!=null){
                        val next=WheelSlotOrder.drop(original,id,fraction)
                        if(next!=previewOrder){
                            previewOrder=next
                            wheel.configurePreview(next,prefs.wheelStyle,prefs.originGlow,prefs.followFinger,prefs.wheelOriginPlacement)
                            wheel.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                    true
                }
                DragEvent.ACTION_DROP->{
                    val fraction=wheel.previewDropFraction(event.x,event.y)
                    if(id!=null&&fraction!=null){
                        val order=WheelSlotOrder.drop(original,id,fraction)
                        if(order!=original){prefs.wheelSlots=order;frame.post{render()}}
                        true
                    }else false
                }
                DragEvent.ACTION_DRAG_EXITED->{
                    previewOrder=original
                    wheel.configurePreview(original,prefs.wheelStyle,prefs.originGlow,prefs.followFinger,prefs.wheelOriginPlacement)
                    true
                }
                DragEvent.ACTION_DRAG_ENDED->{
                    candidate=null;iconTouch=false;dragStarted=false;wheel.editingAction=null
                    wheel.removeCallbacks(hold);wheel.parent?.requestDisallowInterceptTouchEvent(false)
                    wheel.configurePreview(prefs.wheelSlots,prefs.wheelStyle,prefs.originGlow,prefs.followFinger,prefs.wheelOriginPlacement)
                    true
                }
                else->true
            }
        }
    }
    @Suppress("DEPRECATION")
    private fun wheelFunctions(){
        val available=SmartInputPrefs.ACTIONS.filter{it !in prefs.wheelSlots}
        val panel=group()
        val entries=available.map{it as String?}+listOf(null)
        entries.chunked(4).forEach{part->
            val r=LinearLayout(this).apply{setPadding(dp(8),dp(8),dp(8),dp(8))}
            part.forEach{id->
                val tile=if(id==null)wheelRemovalTarget()else wheelTile(id,"+"){
                    if(prefs.wheelSlots.size<6){prefs.wheelSlots=prefs.wheelSlots+id;render()}
                    else Toast.makeText(this,"轮盘最多保留 6 项，请先移出一项",Toast.LENGTH_SHORT).show()
                }.apply{
                    setOnLongClickListener{source->
                        val data=ClipData.newPlainText("wheel",id)
                        if(Build.VERSION.SDK_INT>=24)source.startDragAndDrop(data,View.DragShadowBuilder(source),id,0)else source.startDrag(data,View.DragShadowBuilder(source),id,0)
                    }
                }
                r.addView(tile,LinearLayout.LayoutParams(0,dp(82),1f))
            }
            repeat(4-part.size){r.addView(View(this),LinearLayout.LayoutParams(0,dp(82),1f))}
            panel.addView(r)
        }
    }
    private fun wheelRemovalTarget():View=object:View(this){
        private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas:Canvas){
            val cx=width/2f;val cy=dp(28).toFloat();val radius=dp(20).toFloat()
            pen.color=0xffd34f70.toInt();pen.style=Paint.Style.STROKE;pen.strokeWidth=dp(1).toFloat()
            pen.pathEffect=android.graphics.DashPathEffect(floatArrayOf(dp(3).toFloat(),dp(3).toFloat()),0f)
            canvas.drawCircle(cx,cy,radius,pen);pen.pathEffect=null;pen.strokeWidth=dp(2).toFloat()
            canvas.drawLine(cx-dp(6),cy,cx+dp(6),cy,pen)
        }
    }.apply{
        contentDescription="拖到此处移出轮盘"
        setOnDragListener{view,event->
            val id=event.localState as? String
            if(id !in prefs.wheelSlots)return@setOnDragListener false
            when(event.action){
                DragEvent.ACTION_DRAG_ENTERED->{view.alpha=.5f;true}
                DragEvent.ACTION_DROP->{
                    val next=WheelSlotOrder.remove(prefs.wheelSlots,id!!)
                    if(next!=prefs.wheelSlots){prefs.wheelSlots=next;view.post{render()}}
                    else Toast.makeText(this@SmartSettingsActivity,"轮盘至少保留 1 项",Toast.LENGTH_SHORT).show()
                    true
                }
                DragEvent.ACTION_DRAG_EXITED,DragEvent.ACTION_DRAG_ENDED->{view.alpha=1f;true}
                else->true
            }
        }
    }
    private fun glyph(id:String)=when(id){"time"->"◷";"traditional"->"繁";"symbols"->"#";"clipboard"->"▤";"settings"->"☷";"calculator"->"▦";"quotes"->"▱";else->id}
    private fun wheelTile(id:String,badge:String,action:()->Unit):View=LinearLayout(this).apply{
        orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER;setOnClickListener{action()};contentDescription="${SmartInputPrefs.LABELS[id]} 添加"
        val renderer=RadialMenuView(this@SmartSettingsActivity)
        addView(object:View(this@SmartSettingsActivity){
            private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas:Canvas){
                val cx=width/2f;val cy=height/2f
                pen.color=trackColor;canvas.drawCircle(cx,cy,dp(19).toFloat(),pen)
                renderer.drawIcon(canvas,id,cx,cy,dp(9).toFloat(),ink)
                pen.color=0xff30d958.toInt();canvas.drawCircle(cx+dp(15),cy-dp(15),dp(7).toFloat(),pen)
                pen.color=Color.WHITE;pen.strokeWidth=dp(1).toFloat()
                canvas.drawLine(cx+dp(12),cy-dp(15),cx+dp(18),cy-dp(15),pen)
                canvas.drawLine(cx+dp(15),cy-dp(18),cx+dp(15),cy-dp(12),pen)
            }
        },LinearLayout.LayoutParams(-1,dp(49)))
        val title=when(id){"traditional"->"简繁切换";"calculator"->"计算器";else->SmartInputPrefs.LABELS[id]?:id}
        addView(text(title,14f,muted).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,dp(26)))
    }
    private fun wheelAppearance(){
        section("轮盘线条")
        val styles=listOf("beads" to "珠点","arc" to "弧段","band" to "光带","none" to "无记号","rainbow" to "流光","dewdrop" to "露珠")
        val styleGroup=group()
        styles.chunked(3).forEach{items->
            val r=LinearLayout(this).apply{setPadding(dp(5),dp(4),dp(5),dp(4))}
            items.forEach{(id,name)->r.addView(wheelChoice("wheel_style",id,name,prefs.wheelStyle==id){prefs.wheelStyle=id;render()},LinearLayout.LayoutParams(0,dp(83),1f))}
            styleGroup.addView(r)
        }
        appearanceChoice("wheel_icon_visibility",listOf("selected" to "只显选中","all" to "全部显示","hint" to "打开时提示","nearby" to "只显邻近"),"all")
        appearanceChoice("wheel_focus_style",listOf("lens" to "透镜","origin" to "原地点亮","spotlight" to "聚光"),"lens")
        appearanceChoice("wheel_cursor_placement",listOf("finger" to "跟着手指","above" to "停在上方"),"finger")
        appearanceChoice("wheel_origin_placement",listOf("finger" to "手指下","space_center" to "空格正中"),"finger")
        appearanceChoice("wheel_motion_style",listOf("snappy" to "利落","soft" to "柔和","spring" to "弹性"),"snappy")
        space(14);val g=group();toggle(g,"原点点亮",prefs.originGlow){prefs.originGlow=it;render()};toggle(g,"光标跟随",prefs.followFinger){prefs.followFinger=it;render()}
    }
    private fun wheelChoice(key:String,id:String,name:String,selected:Boolean,action:()->Unit):View=LinearLayout(this).apply{
        orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER;background=if(selected)rounded(trackColor,18)else null
        isSelected=selected;contentDescription=name;setOnClickListener{action()}
        addView(WheelAppearancePreview(this@SmartSettingsActivity,prefs,dark,key,id),LinearLayout.LayoutParams(-1,dp(47)))
        addView(text(name,if(key=="wheel_icon_visibility")12f else 15f,if(selected)ink else muted).apply{gravity=Gravity.CENTER;isSingleLine=true;typeface=if(selected)Typeface.DEFAULT_BOLD else Typeface.DEFAULT},LinearLayout.LayoutParams(-1,dp(29)))
    }
    private fun appearanceChoice(key:String,items:List<Pair<String,String>>,fallback:String){
        space(14)
        section(when(key){"wheel_icon_visibility"->"图标显示";"wheel_focus_style"->"选中效果";"wheel_cursor_placement"->"光标位置";"wheel_origin_placement"->"打开位置";"wheel_motion_style"->"跟手动画";else->"外观"})
        val g=group();val r=LinearLayout(this).apply{setPadding(dp(5),dp(4),dp(5),dp(4))};val current=extra.getString(key,fallback)
        items.forEach{(id,name)->r.addView(wheelChoice(key,id,name,current==id){extra.edit().putString(key,id).apply();render()},LinearLayout.LayoutParams(0,dp(83),1f))};g.addView(r)
    }
    private fun choose(title:String,items:List<String>,selected:Int,action:(Int)->Unit){
        val dialog=Dialog(this).apply{requestWindowFeature(Window.FEATURE_NO_TITLE);setCanceledOnTouchOutside(true)}
        val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(14),dp(12),dp(14),dp(10));background=rounded(groupColor,26)}
        panel.addView(text(title,18f).apply{gravity=Gravity.CENTER;typeface=Typeface.DEFAULT_BOLD},LinearLayout.LayoutParams(-1,dp(44)))
        val scroll=ScrollView(this).apply{isVerticalScrollBarEnabled=false};val list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};items.forEachIndexed{i,value->list.addView(text(value+if(i==selected)"  ✓" else "",18f).apply{gravity=Gravity.CENTER;setOnClickListener{dialog.dismiss();action(i)}},LinearLayout.LayoutParams(-1,dp(48)))};scroll.addView(list);panel.addView(scroll,LinearLayout.LayoutParams(-1,if(items.size>8)dp(360) else -2))
        panel.addView(text("取消",18f,muted).apply{gravity=Gravity.CENTER;setOnClickListener{dialog.dismiss()}},LinearLayout.LayoutParams(-1,dp(45)));dialog.setContentView(panel);dialog.window?.setBackgroundDrawableResource(android.R.color.transparent);dialog.show();dialog.window?.setLayout(resources.displayMetrics.widthPixels-dp(48),-2)
    }
}
