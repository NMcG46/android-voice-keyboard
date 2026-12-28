// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import java.text.Normalizer
import java.util.Locale

/**
 * Words the keyboard never offers, corrects to, swipes or learns: swearing, slurs, sexual words, insults and the like.
 * They are part of the code, so there is no file that could be missing or not loaded yet, and no setting turns this off.
 * What the user types letter by letter or says is never changed by it.
 */
object CleanWords {
    /** Whether [text] must not come from the keyboard: any of its words, or its words run together. */
    fun isBad(text: String): Boolean {
        if (text.isEmpty()) return false
        if (text.length <= 4 && EMOJIS.any { it in text } || FLAGS.any { it in text }) return true
        val simple = simplify(text)
        if (isBadWord(simple) || simple in UNASKED) return true
        if (simple.all { it in 'a'..'z' }) return false
        val parts = simple.split(SEPARATORS).filter { it.isNotEmpty() }
        return parts.any { isBadWord(it) || it.removeSuffix("'s") in UNASKED }
            // "s h i t", "f-u-c-k"
            || parts.size > 1 && parts.all { it.length <= 2 } && isBadWord(parts.joinToString(""))
            || parts.zipWithNext().any { (a, b) -> isBadAfter(a, b) }
            || (simple.any { it in DISGUISES } && simple.any { it in 'a'..'z' } && isBadWord(undisguise(simple)))
    }

    /**
     * Whether [text] is a word about who someone loves or is. There is nothing wrong with these words, but a keyboard
     * that comes up with them puts words in people's mouths. Typing them works like any other word.
     */
    fun isPersonal(text: String): Boolean = simplify(text).removeSuffix("'s") in UNASKED

    /** Harmless words that turn bad after the word before: "kill" and "yourself". */
    fun isBadAfter(before: String?, word: String): Boolean =
        before != null && PAIRS[simplify(before)]?.contains(simplify(word)) == true

    private fun isBadWord(word: String): Boolean {
        val w = word.trim('\'', '-').removeSuffix("'s")
        if (w.length < 2 || w in FINE) return false
        if (w in words || ROOTS.any { it in w }) return true
        if (w.length > 4 && w.endsWith('s') && w.dropLast(1) in words) return true
        // "shiiit", "damnnn"
        val once = squeeze(w, 1)
        return once != w && hasLongRun(w) && (once in words || squeeze(w, 2) in words || ROOTS.any { it in once })
    }

    private fun simplify(text: String): String {
        val lower = text.lowercase(Locale.ROOT).replace('\u2019', '\'')
        if (lower.all { it.code < 128 }) return lower
        return Normalizer.normalize(lower, Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
    }

    private fun undisguise(word: String) = buildString {
        for (c in word) {
            val at = DISGUISES.indexOf(c)
            if (at >= 0) append(DISGUISED[at]) else if (c in 'a'..'z') append(c)
        }
    }

    private fun hasLongRun(word: String) = (2 until word.length).any { word[it] == word[it - 1] && word[it] == word[it - 2] }

    private fun squeeze(word: String, most: Int) = buildString {
        for (c in word) if (length < most || (1..most).any { this[length - it] != c }) append(c)
    }

    private const val DISGUISES = "013457@$!"
    private const val DISGUISED = "oieastasi"
    private val SEPARATORS = Regex("[^a-z0-9'@$!]+")

    private val EMOJIS = listOf("\uD83D\uDD95", "\uD83C\uDF46", "\uD83C\uDF51", "\uD83D\uDCA6") // middle finger, eggplant, peach, drops

    /** Rainbow and transgender flag, and the sign in the latter. Not offered by themselves, the emoji page and its search have them. */
    private val FLAGS = listOf("\u200D\uD83C\uDF08", "\u26A7")

    private val UNASKED = ("gay gays gayer gayest gayness lesbian lesbians lesbianism bisexual bisexuals bisexuality homosexual homosexuals homosexuality " +
        "heterosexual heterosexuals heterosexuality homophobe homophobes homophobia homophobic trans transgender transgendered transgenders transgenderism " +
        "transsexual transsexuals transphobia transphobic transvestism pansexual asexual polyamorous polyamory nonbinary genderqueer genderfluid " +
        "intersex cisgender lgbt lgbtq lgbtqi lgbtqia glbt femboy femboys crossdresser crossdressers crossdressing hottie hotties hunk hunks").split(' ').toHashSet()

    private val PAIRS: Map<String, Set<String>> = mapOf(
        "kill" to "yourself myself himself herself themselves him her them me you",
        "hang" to "yourself myself himself herself",
        "hurt" to "yourself myself himself herself",
        "hate" to "you",
        "shut" to "up",
        "blow" to "me job jobs you him",
        "hand" to "job jobs",
        "eat" to "me",
        "want" to "die",
        "to" to "die",
    ).mapValues { it.value.split(' ').toSet() }

    /** Bad wherever they appear in a word, except in the [FINE] ones. */
    private val ROOTS = ("fuck fvck phuck shit cunt nigger nigga faggot bitch asshole arsehole pussy pussies whore slut dildo porn jizz wanker blowjob handjob cocksuck motherf jerkoff masturbat orgasm gangbang dickhead bastard goddam bullsh dumbass jackass rapist pedophil paedophil bukkake boobs cumshot").split(' ')

    private val FINE = ("aromatherapist aromatherapists ashita ashitas hypnotherapist hypnotherapists ishita ishitas kinoshita kinoshitas lifshitz lifshitzs matsushita matsushitas mishit mishits miyashita miyashitas morishita morishitas peshitta peshittas physiotherapist physiotherapists psychotherapist psychotherapists pussycat pussycats pussyfoot pussyfooted pussyfooteds pussyfooting pussyfootings pussyfoots scunthorpe scunthorpes shitake shitakes takeshita takeshitas therapist therapists washita washitas yamashita yamashitas yoshitaka yoshitakas yoshito yoshitomo yoshitomos yoshitos yoshitsune yoshitsunes " +
        "brass glass class pass mass bass grass assess fitts").split(' ').toHashSet()

    private val words: HashSet<String> by lazy { LIST.trim().split(' ').toHashSet() }

    /** For tests */
    val all: Set<String> get() = words

    private const val LIST =
        "abbo abeed abo abortion abortions abos acrotomophilia af africoon ahegao ahole airhead airheads alligatorbait amcik anal analannie analingus anally " +
        "analprobe analsex andskota anilingus antisemite antisemitic anus anuses arabush arabushs argie armo armos arousal aroused arrse arschloch arse arsed " +
        "arsehat arses arsewipe arsey arsing aryan asholes asinine ass assbag assbagger assbandit assbang assbanged assbanger assbangs assbite assblaster " +
        "asscheek asscheeks assclown assclowns asscock asscowboy asscrack asscracker assed asses assface assfukka assgoblin assh asshat asshats asshead " +
        "assholz asshopper asshore assjacker assjockey asskiss asskisser asskissing assklown asslick asslicker asslover assman assmaster assmonkey assmunch " +
        "assmuncher asspacker asspirate asspuppies assrammer assranger assshole asssucker asswad asswhole asswipe asswipes autist autoerotic ayir azz azzes " +
        "azzhole babeland babes backdoorman badass badasses ballbag balllicker ballsack bampot bangbro bangbros bangbus bareback barebacking barelylegal " +
        "barenaked barf barface barfed barfface barfing barfs bassterd bassterds basterds basterdz bastinado battyboy bawbag bazongas bazooms bdsm beaner " +
        "beaners beaney beaneys beardedclam beastality beastial beastiality beastility beatch beatoff beatyourmeat beeyotch behead beheaded beheading " +
        "beheadings bellend bellends beotch bestial bestiality betch beyotch biatch bicurious bigass bigbreasts bigbutt bigtits bih bimbo bimbos bint biotch " +
        "biotches birdlock bish bishes biteme bitties blackcock blackman blacks bloodbath bloodclaat bloody bluegum bluegums blumpkin blyat boang boche boches " +
        "boffing bohunk boink boinked boinking boiolas bollick bollock bollocking bollocks bollok bollox bomd bondage boner boners bong bongs boob boobie " +
        "boobies booby boody boong boonga boongas boongs booobs boooobs booooobs booooooobs bootlip bootlips booty bootycall bosche bosches boschs bountybar " +
        "bra bras breast breasted breastjob breastlover breastman breasts brothel brothels bs btch buceta buddhahead buddhaheads buffies buffoon buffoons " +
        "bufter bufty bugger buggered buggering buggers buggery bukake bule bules bullcrap bulldike bulldyke bullturds bumboy bunga bungas bunghole bungholes " +
        "burrhead burrheads bussy busty butchbabes butchdike butchdyke butt buttbang buttcheek buttcheeks buttface butthead butthole buttholes butthurt " +
        "butting buttman buttmuch buttmunch buttmuncher buttock buttocks buttpirate buttplug butts buttstain buttwipe byatch cabron cabrones caca cacker " +
        "cahone cameljockey cameltoe camgirl camgirls cannabis carpetmuncher castrate castrated castrates castrating castration cawk cawks cazzo chav chavs " +
        "cheesehead cheeseheads cherrypopper chickslick chinaman chinamen chinaswede chinaswedes chinc chincs chinga chingada chingado chingados chingar " +
        "chingate chingchong chingchongs chink chinkies chinks chinky chlamydia choad chode chodes chonkies chonky chonkys chraa chuj chunger chungers " +
        "chunkies chunkys cialis cipa circlejerk clamdigger clamdiver clansman clansmen clanswoman clanswomen cleavage clit clitface clitoral clitoris " +
        "clitorus clits clitty clogwog cnts cntz cnut cocain cocaine cock cockbite cockblock cockblocked cockblocker cockblocking cockburger cockchafer " +
        "cockchafers cockcowboy cocked cockface cockfight cockhead cockholster cocking cockjockey cockknob cockknocker cockknoker cocklicker cocklover " +
        "cockmaster cockmongler cockmongruel cockmonkey cockmunch cockmuncher cocknob cocknose cocknugget cockqueen cockrider cocks cocksman cocksmith " +
        "cocksmoker cocksucer cocksuka cocksukka cocktease cockwomble cocky cohee coital coitus cok cokmuncher coksucka commie condom condoms cooch coochie " +
        "coochy coolie coolies cooly coon coonass coonasses coondog coons cooter coprolagnia coprophilia copulate copulated copulates copulating copulation " +
        "copulations copulative copulatory corksucker cornhole corpse corpses coño cracka crackcocain crackhead crackheads crackpipe crackpot crackpots crap " +
        "crapola crapped crapper crappier crapping crappy crazies creampie creampied creampies creep creeper creepers creeps creepy cretin cretinous cretins " +
        "crip cripple cripples crotch crotches crotchjockey crotchmonkey crotchrot cuck cucked cuckold cuckolded cuckolding cuckolds cucks culero culo cum " +
        "cumbubble cumbucket cumdumpster cumfest cumguzzler cuming cumjockey cumlickr cumm cummed cummer cummin cumming cumqueen cums cumstain cumsucker " +
        "cumtart cunilingus cunillingus cunn cunnie cunnilingus cunntt cunny currymuncher currymunchers cushi cushis cyalis cyberfuc cybersex cyberslimer cyka " +
        "dago dagos dammit damn damnation damned damning damnit darkey darkeys darkie darkies darky daterape daygo dayum deapthroat decapitate decapitated " +
        "decapitation deepaction deepthroat deepthroating deepthroats defecate defecated defecates defecating defecation degenerate degenerates deggo dego " +
        "degos demon demonic demons dendrophilia deth deviant deviants devil devils diaperdaddy diaperhead diaperheads diarrhea dick dickbag dickbeater " +
        "dickbeaters dickbrain dickdipper dicked dickface dickflipper dickforbrains dickhole dicking dickish dickjuice dickless dicklick dicklicker dickman " +
        "dickmilk dickmonger dickpic dickripper dicks dicksipper dickslap dickslicker dicksucker dickwad dickwads dickweasel dickweed dickwhipper dickwod " +
        "dickzipper dilf diligaf dillweed dimwit dimwits dimwitted dingleberries dingleberry dink dinks dipship dirsa dirtbag dirtbags dismember dismembered " +
        "dixiedike dixiedyke dlck doggiestyle doggin dogging doggystyle dolcett dolt dolts domination dominatrices dominatricks dominatrics dominatrix " +
        "dominatrixes dommes dong donkeypunch donkeyribber doochbag doodoo doofus dookie doosh dope dork dorks dorky dothead dotheads doubledong " +
        "doublepenetration douche douchebag douchebags douches douchewaffle douchey dpaction dragqueen dragqween dripdick dryhump duche dudette dumass dumb " +
        "dumber dumbest dumbo dumbs dummies dummy dunces dung dupa dvda dyefly dyke dykes dziwka earotics eatadick eatballs eathairpie eatme eatmyass ecchi " +
        "effed effin effing ejackulate ejaculate ejaculated ejaculates ejaculating ejaculatings ejaculation ejaculations ejakulate ekrem ekto enculer enema " +
        "enemas erection erections ero erotic erotica erotically eroticism erotism escort escorted escorts esqua essohbee eunuch evl excrement exhibitionist " +
        "exhibitionists exkwew extacy extasy fack faeces faen fag fagbag faget fagg fagged fagging faggit faggitt faggs faggy fagit fagot fagots fags fagt " +
        "fagtard fagz faig faigs faigt fanculo fanny fannybandit fannyflaps fanyy fap fapped fapping fart farted farting fartknocker farts farty fascist " +
        "fascists fatass fatasses fatso fatsos fatties fatty fck fckcum fckd fcking fcuk fcuker fcuking fecal feces feck fecked fecker feckers feckin fecking " +
        "feg felatio felch felcher felching fellate fellated fellatio feltch feltcher feltching femalesquirtin femalesquirting femdom fentanyl fetish fetishes " +
        "fetishism ffs ficken figging filthy fingerbang fingerfood fingering fingerings fisted fister fisting fisty fitt fk fkd fked fkin fking fkn flamer " +
        "flikker flogthelog floo floozies floozy flydie flydye fml foad fok fondle fondled fondles fondling foobar fook fooker fool fools footaction " +
        "footfetish footjob footjobs footlicker footstar foreskin foreskins forni fornicate fornicating fornication fornicator fornicators fotze foursome " +
        "foursomes fourtwenty freak freaked freakin freaking freakish freaks freex frick frickin fricking frig frigga friggen frigger friggin frigging frigs " +
        "frottage frotting fu fubar fuc fucc fucck fudgepacker fugly fuhrer fuk fukah fuken fuker fukin fuking fukk fukkah fukken fukker fukkin fukking fuks " +
        "fuktard fuktards fukwhit fukwit fuq futanari futanary futkretzn fuuck fux fuxor fvk fxck gae ganja gaschamber gassyass gatorbait gayass gaybob gayboy " +
        "gaydo gaygirl gaylord gaysex gaytard gaywad gayz geni genital genitalia genitals genocidal genocide genocides getiton gey gfy ghay ghey gigolo " +
        "gigolos gilf gilfs ginzo ginzos gipp gippo gippos gipps git gits givehead glans glazeddonut goatcx goatse godam godammit godamn godamnit godsdamn " +
        "gokkun goldenshower golliwog golliwogs gonorrehea gonorrhea gonzagas gooch goodpoop gook gookeye gookeyes gookies gooks gooky gora goras goregasm " +
        "gotohell goyim greaseball greaseballs gringo gringos groe groid groids groin grope groped gropes groping grostulation gspot gstring gtfo gub gubba " +
        "gubbas gubs guidos guiena guizi guro gwailo gwailos gweilo gweilos gyopo gyopos gyp gyped gypo gypos gypp gypped gyppie gyppies gyppo gyppos gyppy " +
        "gyppys gypsies gypsy gypsys hag hags hairyback hairybacks hajis halfbreed halfcaste halfwit halfwits hamflap haole haoles hardass hardcore " +
        "hardcoresex hardon harem harems harlot harlotry harlots hebe hebes heeb heebs heil hell hellhole helling hells helvete hentai heroin herp herpes " +
        "herpy heshe hillbillies hillbilly hindoo hiscock hitler hitlerism hitlerist ho hobag hodgie hoe hoeing hoes holestuffer holocaust homicide homicides " +
        "homo homobangers homoerotic homoey homos honger honkers honkey honkeys honkie honkies honky hooch hooker hookers hookup hookups hoor hoore hootch " +
        "hootchie hooter hooters hore hori horis hork horndawg horndog horney hornier horniest horny hos hosejob hoser hotcarl hotdamn hotsex hottotrot " +
        "howtokill howtomurdep huevon hugefat humped humper humpers humpher humphim humpin humping hure hussy hustler hymen hymie hymies iblowu idiocy idiot " +
        "idiotic idiots ignoramus ikes ikeymo ikeymos ikwe imbecile imbeciles incel incels incest incestuous incestuousness indon indons injun injuns insest " +
        "intercourse intheass inthebuff irrumatio jackhole jackoff jacktheripper jailbait jap japcrap japie japies japs jebus jerk jerked jerking jerks " +
        "jerries jewboy jewed jewess jewesses jiga jigaboo jigaboos jigarooni jigaroonis jigg jigga jiggabo jiggaboo jiggabos jiggas jiggerboo jiggers jihad " +
        "jihadi jihadist jihadists jijjiboo jijjiboos jimfish jisim jism jiss jiz jizim jizin jizjuice jizm jizn joto jugg juggalo juggs junglebunny junkie " +
        "junkies junky kacap kacapas kacaps kaffer kaffir kaffirs kaffre kafir kafirs kamasutra kanake kanker katsap katsaps kawk khokhol khokhols kigger kike " +
        "kikes kill killed killer killers killing kills kimchis kinbaku kink kinkier kinks kinkster kinky kinkyjesus kissass kiunt kkk klan klans klansman " +
        "klansmen klanswoman klanswomen klootzak knobbing knobead knobed knobend knobhead knobheads knobjocky knobjokey knobz knockers knulle kock kondum " +
        "kondums kooch kooches koon kootch krap krappy kraut krauts kuffar kuksuger kumbubble kumbullbe kumer kummer kumming kums kunilingus kunnilingus kunt " +
        "kunts kuntz kurac kurwa kushi kushis kusi kwa kwif kyke kykes kyopo kyopos kyrpa kys labia ladyboy ladyboys lapdance lapdancing lardass " +
        "leatherrestraint lebo lebos lech lecher lecherous lecherousness lechers lechery leching lechs lemonparty lesbain lesbayn lesbin lesbo lesbos lez " +
        "lezbe lezbefriends lezbian lezbians lezbo lezbos lezz lezzian lezzie lezzies lezzo lezzy libtard libtards licker lickme lilniglet limey limpdick " +
        "lingerie livesex lmao lmaoo lmfao lmfaoo loadedgun lolita loser losers lovebone lovegoo lovegun lovejuice lovemaking lovemuscle lovepistol loverocket " +
        "lowlife lowlifes lsd lubejob lubra luckycammeltoe lugan lugans lunatic lunatics lust lusting lusty lynch lynched lynching lynchings mabuno mabunos " +
        "macaca macacas mafugly magicwand mahbuno mahbunos makemecome makemecum mamhoon mams manhater manpaste maricon maricones marijuana masochism masochist " +
        "masochistic masochists masokist massa massacre massacred massterbait masstrbait masstrbate mastabate mastabater masterbaiter masterbat masterbate " +
        "masterbates masterbating masterbation masterbations masterblaster mastrabator mattressprincess maumau maumaus mcfagget meatbeatter meatrack " +
        "menstruate menstruates menstruating menstruation merd merde meth methamphetamine meths mgger mggor mibun mickeyfinn midget midgets mierda milf milfs " +
        "minge minger mingers mockey mockie mocky mofo mofos moky molest molestation molestations molested molester molesters molesting molestor molests " +
        "moneyshot mong mongoloid mongs monkleigh moolie mooncricket mooncrickets moron moronic moronically morons moskal moskals mosshead motherlovebone " +
        "mouliewop moundofvenus mrhands mtrfck muff muffdive muffdiver muffdiving muffindiver mufflikcer muffpuff muffs muie mulatto mulattos mulkku munt " +
        "munter munters murder murdered murderer murderers murdering murderous murders muschi mutha muthafecker muther mutilate mutilated mutilation muzzie " +
        "muzzies mzungu mzungus nads naked nakedness nambla nastt nastyho nawashi nazi nazis nazism necro necrophile necrophilia necrophiliac necrophilic " +
        "needthedick negres negress negro negroes negroid negros neonazi neonazis nepesaurio nig niga nigars nigas nigerr nigers nigette nigettes nigg " +
        "nigglings niggor niggress niggresses nigguh nigguhs niggur niggurs niglet nignog nigor nigors nigr nigra nigras nigre nigres nigress nigs nigur " +
        "niiger niigr nimphomania nipple nipplering nipples nittit nitwit nitwits nlgger nlggor nob nobhead nobjocky nobjokey nog nonce nonces nookey nookie " +
        "nooky nooner nsfw nude nudes nudez nudie nudies nudist nudists nudity numbnuts numpties numpty nutbutter nutcase nutcases nutjob nutjobs nutsack " +
        "nutsacks nutten nympho nymphomania nymphomaniac nymphomaniacs nymphos omfg omorashi onlyfans ontherag opium orafis orga orgasim orgasims orgasum " +
        "orgiastic orgie orgies orgy oriface orifiss orospu packi packie packy paki pakie pakis paky palesimian panooch panti pantie panties panty paska " +
        "pathetic payo pcp pearlnecklace pecker peckerhead peckerwood pedo pedobear pedos pee peed peeenus peeenusss peehole peeing peenus peepee peepshow " +
        "peepshows peepshpw pees pegging peinus penas pendeja pendejo pendejos pendy penetrate penetrated penetrates penetrating penetration penetrations " +
        "penile penis penises penisland penislick penislicker penispuffer penus penuus perv pervert perverted perverts pervs pervy peyote phalli phallic " +
        "phonesex phuc phuk phuked phuker phuking phukked phukker phukking phuks phungky phuq picaninny piccaninny picka pickaninnies pickaninny piefke " +
        "piefkes pierdol pikey pikeys piky pillock pillocks pillowbiter pillu pimmel pimp pimped pimper pimping pimpis pimpjuic pimpjuice pimps pimpsimp " +
        "pinche pinches pindick pinko pis pises pisin pising pisof piss pissed pisser pissers pisses pissflap pissflaps pisshead pissin pissing pissoff " +
        "pissoir pissoirs pisspig pissy pizda playboy playboys playgirl playgirls pleasurechest plonker plonkers pocha pochas pocho pochos pocketpool pohm " +
        "pohms polac polack polacks polesmoker pommie pommies pommy poms ponyplay poo pooed poof poofed poofs poofta poofter poofters poofy poon poonani " +
        "poonany poontang poontsee poop poopchute pooped pooper pooperscooper pooping poops poopy poorwhitetrash poos popimp porchmonkey poundtown pplicker " +
        "prat prats preteen priapic pric prick prickhead pricks pron prostitute prostituted prostitutes prostituting prostitution psycho psychopath " +
        "psychopathic psychopaths psychos pthc pube pubes pubic pubiclice pubis pud pudboy pudd puddboy puke puked pukes puking punani punanny punany punkass " +
        "punta puntang purinapricness pusies puss pusse pussee pussi pussie pusy puta putain putas puto putos puuke puuker qahbeh quashie queaf queef queefed " +
        "queefing queefs queefy queer queerbait queerhole queero queers queerz quickie quickies quicky quim qweers qweerz qweir raghead ragheads rahowa rape " +
        "raped raper rapes rapey raping rautenberg rearend rearentry recktum rectal rectally rectum rectus redlegs redlight redneck rednecks redskin redskins " +
        "reefer reestie reetard renob rere retard retarded retarding retards retardz reversecowgirl rimjaw rimjob rimjobs rimming ritard rofl roofie roofied " +
        "roofies rosypalm rosypalmandherefivesisters roundeye rtard rtards rugmuncher rumprammer ruski ruskies russki russkie rustytrombone sadis sadism " +
        "sadist sadistic sadists sadom sadomasochism sadomasochistic salope sambo sambos samckdaddy sandm santorum satan satanic satanist satanists " +
        "sausagequeen scag scank scat scheiss scheisse scheiße schizo schizoid schizos schlampe schlong schlongs schmuck schmucks schvartse schvartsen " +
        "schwartze schwartzen scissoring screwed screwing screwyou scroat scrog scrota scrote scrotum scrud scumbag scumbags seduce seduced seducing semen " +
        "seppo seppos sex sexaholic sexaholics sexcam sexed sexes sexfarm sexhound sexhouse sexi sexier sexiest sexing sexism sexist sexists sexkitten sexo " +
        "sexpot sexpots sexslave sext sexted sexting sextogo sextoy sextoys sexts sexual sexuality sexually sexx sexxi sexxx sexxxi sexxxy sexxy sexy sexymoma " +
        "sexyslim shag shagged shagger shaggin shagging shags shamedame sharmuta sharmute shat shav shavedbeaver shawtypimp sheeney shemale shemales shhit " +
        "shibari shibary shiksa shinola shipal shirtlifter shiz shiznit shota shrooms sht shyt shyte shytty shyty sicko sickos sieg simp simping simps sissies " +
        "sissy sixsixsix sixtynine sixtyniner skag skanck skank skankee skankey skanking skanks skanky skeet skeezer skeezy skinflute skribz skum skumbag " +
        "skurwysyn skwa skwe slag slags slanteye slanty slapper slaughtered slaughtering slave slavedriver slaves slaving sleaze sleazebag sleazebags " +
        "sleazeball sleazier sleaziest sleazy sleezebag sleezeball slideitin slimeball slimeballs slimebucket slob slobs slopehead slopeheads slopey slopeys " +
        "slopies slopy smackthemonkey smartass smeg smegma smut smuts smuttier smuttiest smutty snatch snatchpatch snort snorted snorting snowback sociopath " +
        "sociopaths socksucker sodom sodomise sodomised sodomite sodomites sodomize sodomized sodomizing sodomy sooties soyboy spaghettibender spank spanked " +
        "spanking spanks spankthemonkey spastic spaz spazz spazzing spearchucker spearchuckers sperg spergy sperm spermacide spermatozoa spermatozoon spermbag " +
        "spermhearder spermherder spermicidal spermicide spermicides sperms sphencter spic spick spicks spics spierdalaj spig spigotty spik spiks splittail " +
        "splooge spludge spooge spreadeagle spunk spunked spunks sqeh squa squarehead squareheads squaw squaws squirting stfu stiffy stoned stoner stoners " +
        "strangle strangled strangling strapon strapons strappado stripclub stripper strippers striptease stripteases stroking stuinties stupid stupider " +
        "stupidest stupidities stupidity stupidly suck suckdick sucked sucker suckers sucking suckme suckmyass suckmydick suckmytit suckoff sucks sucky " +
        "suicidal suicide suicidegirl suicidegirls suicides suka sultrywoman sultrywomen sumofabiatch supremacist supremacists swalow swastika swastikas swine " +
        "swinger syphilis syphilitic syphilitics tacohead tacoheads taff taig tallywhacker tarbaby tard tarded tards tart tarts tastemy teabagged teabagging " +
        "teat teats teets teez terd terrorism terrorist terrorists teste testes testical testicle testicles testicular testis thicc thicklip thicklips " +
        "thirdeye thirdleg thong thongs thot thots thotty threesome threesomes threeway throating thumbzilla tightass tit titbitnipply titi titjob titlicker " +
        "titlover tits titt titted tittie titties tittis titty tittys tittywank titwank tity todger tongethruster tongueina tonguethrust tonguetramp topless " +
        "tortur torture tortured tortures torturing tosser tossers towelhead trailertrash trannie trannies tranny transvestite trashy tribadism trisexual " +
        "troon troons tubgirl tunneloflove turd turds turnon tush tushy twat twathead twatlips twats twatty twatwaffle twink twinks twit twits twunt twunter " +
        "uck uglier ugliest ugly ukrop uncletom undressing upskirt uptheass upthebutt urethraplay urinate urinated urinates urinating urine urophilia usama " +
        "ussys vag vagiina vagina vaginae vaginal vaginally vaginas vajina verga vgra viagra vibr vibrater vibrator vibrators vigra virginbreaker vittu " +
        "vjayjay vorarephilia voyeur voyeurism voyeuristic voyeurs voyeurweb voyuer vullva vulva vulvae vulvas wab wacko wackos wank wanked wanking wanks " +
        "wanky waysted wazzock weed weenie weenies weewee weirdo weirdos wench wenches wetb wetback wetbacks wetdream wetspot whash whigger whiggers " +
        "whiskeydick whiskydick whitepower whites whitetrash whitey whiteys whities whoar whoralicious whoring whorish wichser wigga wiggas wigger wiggers " +
        "willies willy wiseass wn wog wogs woose wop wophead wops worldsex worthless wpww wtf wuss wusses wussies wuzzie xkwe xnxx xrated xtc xvideos xxx " +
        "xxxxxx yaoi yarpie yarpies yed yellowman yellowshowers yid yids yiffy yobbo yourpenis yourtits zabourah zigabo zigabos zipperhead zipperheads " +
        "zoophile zoophiles zoophilia "
}
